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

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wildfly.prospero.metadata.ProsperoMetadataUtils;

public class PendingDeletesTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private Path installation;

    @Before
    public void setUp() throws Exception {
        installation = temp.newFolder("installation").toPath();
        Files.createDirectories(installation.resolve(ProsperoMetadataUtils.METADATA_DIR));
    }

    @Test
    public void noPendingFileIsNoop() {
        PendingDeletes.process(installation);

        assertThat(PendingDeletes.getFile(installation)).doesNotExist();
    }

    @Test
    public void removesFilesAndEmptyDirectories() throws Exception {
        createFile("modules/foo/1.0/foo.jar");
        createFile("modules/foo/1.0/module.xml");
        createFile("modules/foo/1.1/foo.jar");

        PendingDeletes.write(installation,
                List.of("modules/foo/1.0", "modules/foo/1.0/foo.jar", "modules/foo/1.0/module.xml"));
        PendingDeletes.process(installation);

        assertThat(installation.resolve("modules/foo/1.0")).doesNotExist();
        assertThat(installation.resolve("modules/foo/1.1/foo.jar")).exists();
        assertThat(PendingDeletes.getFile(installation)).doesNotExist();
    }

    @Test
    public void keepsNonEmptyDirectories() throws Exception {
        createFile("modules/foo/main/foo-1.0.jar");
        createFile("modules/foo/main/foo-1.1.jar");

        PendingDeletes.write(installation, List.of("modules/foo/main/foo-1.0.jar", "modules/foo/main"));
        PendingDeletes.process(installation);

        assertThat(installation.resolve("modules/foo/main/foo-1.0.jar")).doesNotExist();
        assertThat(installation.resolve("modules/foo/main/foo-1.1.jar")).exists();
        assertThat(PendingDeletes.getFile(installation)).doesNotExist();
    }

    @Test
    public void ignoresEntriesOutsideOfInstallation() throws Exception {
        final Path outside = temp.newFile("outside.txt").toPath();
        createFile(ProsperoMetadataUtils.METADATA_DIR + "/installer-channels.yaml");
        createFile(".galleon/hashes/foo");
        createFile(ApplyStageBackup.BACKUP_FOLDER + "/foo");

        PendingDeletes.write(installation, List.of(
                "../outside.txt",
                outside.toAbsolutePath().toString(),
                ProsperoMetadataUtils.METADATA_DIR + "/installer-channels.yaml",
                ".galleon/hashes/foo",
                ApplyStageBackup.BACKUP_FOLDER + "/foo",
                "modules/../.galleon/hashes/foo"));
        PendingDeletes.process(installation);

        assertThat(outside).exists();
        assertThat(installation.resolve(ProsperoMetadataUtils.METADATA_DIR + "/installer-channels.yaml")).exists();
        assertThat(installation.resolve(".galleon/hashes/foo")).exists();
        assertThat(installation.resolve(ApplyStageBackup.BACKUP_FOLDER + "/foo")).exists();
        assertThat(PendingDeletes.getFile(installation)).doesNotExist();
    }

    @Test
    public void keepsEntriesThatStillCannotBeRemoved() throws Exception {
        createFile("modules/foo/1.0/foo.jar");
        final Path lockedDir = installation.resolve("modules/foo/1.0");

        PendingDeletes.write(installation, List.of("modules/foo/1.0/foo.jar", "modules/foo/1.0"));
        lockedDir.toFile().setWritable(false);
        try {
            Assume.assumeFalse("Unable to simulate a locked file (running as root or on Windows)",
                    canDelete(lockedDir.resolve("probe")));

            PendingDeletes.process(installation);

            assertThat(lockedDir.resolve("foo.jar")).exists();
            assertThat(PendingDeletes.read(installation))
                    .containsExactly("modules/foo/1.0/foo.jar", "modules/foo/1.0");
        } finally {
            lockedDir.toFile().setWritable(true);
        }

        PendingDeletes.process(installation);

        assertThat(lockedDir).doesNotExist();
        assertThat(PendingDeletes.getFile(installation)).doesNotExist();
    }

    @Test
    public void writeListsFilesBeforeDirectoriesDeepestFirst() throws Exception {
        createFile("modules/a/b/c/file.jar");
        createFile("modules/other.jar");

        PendingDeletes.write(installation, List.of("modules/a", "modules/a/b/c", "modules/a/b/c/file.jar",
                "modules/a/b", "modules/other.jar"));

        assertThat(Files.readAllLines(PendingDeletes.getFile(installation), StandardCharsets.UTF_8))
                .containsExactly("modules/a/b/c/file.jar", "modules/other.jar",
                        "modules/a/b/c", "modules/a/b", "modules/a");
    }

    @Test
    public void readIgnoresByteOrderMarkAndBlankLines() throws Exception {
        Files.write(PendingDeletes.getFile(installation),
                "\uFEFFmodules/foo.jar\r\n\r\nmodules/bar.jar\r\n".getBytes(StandardCharsets.UTF_8));

        assertThat(PendingDeletes.read(installation)).containsExactly("modules/foo.jar", "modules/bar.jar");
    }

    private void createFile(String relative) throws Exception {
        final Path file = installation.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, relative);
    }

    private static boolean canDelete(Path probe) {
        // a read-only directory prevents creating and deleting entries, unless running as a privileged user
        try {
            Files.createFile(probe);
            Files.delete(probe);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
