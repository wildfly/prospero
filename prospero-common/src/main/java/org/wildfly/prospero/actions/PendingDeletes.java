/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.wildfly.prospero.actions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.wildfly.prospero.ProsperoLogger;
import org.wildfly.prospero.api.InstallationMetadata;
import org.wildfly.prospero.metadata.ProsperoMetadataUtils;

/**
 * Keeps track of installation files that could not be removed during an operation and removes them later.
 * <p>
 * On Windows, files opened by a running JVM (e.g. the jars of the modules used by the installation manager itself)
 * cannot be deleted. When applying a candidate, such files are recorded in {@code .installation/.pending-deletes}.
 * The start scripts remove them as soon as the JVM exits, and as a fallback, they are removed the next time
 * the installation manager runs.
 * <p>
 * Each line of the file is a path relative to the installation root, using {@code /} as a separator. Files are
 * listed first, followed by directories (deepest first). Directories are only removed if they are empty.
 */
public final class PendingDeletes {

    public static final String PENDING_DELETES_FILE = ".pending-deletes";
    private static final char BOM = '\uFEFF';

    private PendingDeletes() {
    }

    static Path getFile(Path installationDir) {
        return installationDir.resolve(ProsperoMetadataUtils.METADATA_DIR).resolve(PENDING_DELETES_FILE);
    }

    /**
     * reads the paths scheduled for deletion.
     *
     * @param installationDir - root of the installation
     * @return relative paths scheduled for deletion, or empty set if there are none
     * @throws IOException - if the file exists but cannot be read
     */
    static Set<String> read(Path installationDir) throws IOException {
        final Set<String> entries = new LinkedHashSet<>();
        final Path file = getFile(installationDir);
        if (!Files.exists(file)) {
            return entries;
        }
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            // the file may be rewritten by PowerShell, which can add a BOM
            final String entry = line.replace(String.valueOf(BOM), "").trim();
            if (!entry.isEmpty()) {
                entries.add(entry);
            }
        }
        return entries;
    }

    /**
     * persists the paths scheduled for deletion. Files are written before directories, and directories are ordered
     * deepest first, so that the start scripts can process the file line by line. Removes the file if {@code paths}
     * is empty.
     *
     * @param installationDir - root of the installation
     * @param paths - relative paths scheduled for deletion
     * @throws IOException - if unable to write or remove the file
     */
    static void write(Path installationDir, Collection<String> paths) throws IOException {
        final Path file = getFile(installationDir);
        if (paths.isEmpty()) {
            Files.deleteIfExists(file);
            return;
        }

        final List<String> files = new ArrayList<>();
        final List<String> dirs = new ArrayList<>();
        for (String path : paths) {
            if (Files.isDirectory(installationDir.resolve(path))) {
                dirs.add(path);
            } else {
                files.add(path);
            }
        }
        dirs.sort((a, b) -> Integer.compare(depth(b), depth(a)));

        final List<String> lines = new ArrayList<>(files);
        lines.addAll(dirs);
        Files.createDirectories(file.getParent());
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    private static int depth(String path) {
        return path.split("/").length;
    }

    /**
     * removes files and empty directories scheduled for deletion in {@code installationDir}. Entries that still cannot
     * be removed are kept for the next attempt. This method never throws.
     *
     * @param installationDir - root of the installation
     */
    public static void process(Path installationDir) {
        if (installationDir == null || !Files.exists(getFile(installationDir))) {
            return;
        }

        try {
            final Path root = installationDir.toAbsolutePath().normalize();
            final List<String> files = new ArrayList<>();
            final List<String> dirs = new ArrayList<>();
            for (String entry : read(root)) {
                final Path path = resolve(root, entry);
                if (path == null) {
                    ProsperoLogger.ROOT_LOGGER.debugf("Ignoring invalid entry [%s] in %s", entry, getFile(root));
                } else if (Files.isDirectory(path) && !Files.isSymbolicLink(path)) {
                    dirs.add(entry);
                } else {
                    files.add(entry);
                }
            }
            dirs.sort((a, b) -> Integer.compare(depth(b), depth(a)));

            final List<String> remaining = new ArrayList<>();
            int deleted = 0;
            for (String entry : files) {
                final Path path = resolve(root, entry);
                try {
                    if (Files.deleteIfExists(path)) {
                        deleted++;
                        ProsperoLogger.ROOT_LOGGER.debugf("Removed pending file %s", path);
                    }
                } catch (IOException e) {
                    ProsperoLogger.ROOT_LOGGER.debugf("Unable to remove pending file %s: %s", path, e.getMessage());
                    remaining.add(entry);
                }
            }

            for (String entry : dirs) {
                final Path path = resolve(root, entry);
                try {
                    Files.deleteIfExists(path);
                    ProsperoLogger.ROOT_LOGGER.debugf("Removed pending directory %s", path);
                } catch (DirectoryNotEmptyException e) {
                    if (containsAny(path, root, remaining)) {
                        // still contains files we were not able to remove - try again next time
                        remaining.add(entry);
                    } else {
                        // the directory contains other files - keep it
                        ProsperoLogger.ROOT_LOGGER.debugf("Not removing non-empty directory %s", path);
                    }
                } catch (IOException e) {
                    ProsperoLogger.ROOT_LOGGER.debugf("Unable to remove pending directory %s: %s", path, e.getMessage());
                    remaining.add(entry);
                }
            }

            write(root, remaining);

            if (deleted > 0) {
                ProsperoLogger.ROOT_LOGGER.pendingFilesDeleted(deleted, root);
            }
        } catch (IOException | RuntimeException e) {
            ProsperoLogger.ROOT_LOGGER.debugf(e, "Unable to process pending deletes in %s", installationDir);
        }
    }

    private static boolean containsAny(Path dir, Path root, List<String> entries) {
        return entries.stream().map(e -> resolve(root, e)).anyMatch(p -> p != null && p.startsWith(dir));
    }

    /**
     * resolves the entry against the installation root. Returns {@code null} if the entry points outside of the
     * installation or into the installation metadata folders.
     */
    static Path resolve(Path root, String entry) {
        final Path path;
        try {
            path = root.resolve(entry).normalize();
        } catch (RuntimeException e) {
            return null;
        }
        if (!path.startsWith(root) || path.equals(root)) {
            return null;
        }
        final String first = root.relativize(path).getName(0).toString();
        if (first.equals(ProsperoMetadataUtils.METADATA_DIR)
                || first.equals(InstallationMetadata.GALLEON_INSTALLATION_DIR)
                || first.equals(ApplyStageBackup.BACKUP_FOLDER)) {
            return null;
        }
        return path;
    }
}
