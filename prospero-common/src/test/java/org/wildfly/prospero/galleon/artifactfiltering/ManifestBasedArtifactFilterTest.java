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

package org.wildfly.prospero.galleon.artifactfiltering;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wildfly.channel.ChannelManifest;
import org.wildfly.channel.ChannelManifestMapper;
import org.wildfly.channel.Stream;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ManifestBasedArtifactFilterTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void versionPatternHasToMatchWholeVersion() throws Exception {
        final ManifestBasedArtifactFilter filter = filterWithPattern("1\\.0\\..*");

        assertTrue(filter.test(version("1.0.3")));
        assertFalse(filter.test(version("2.1.0.CR1")));
    }

    @Test
    public void versionPatternDoesNotMatchLongerVersion() throws Exception {
        final ManifestBasedArtifactFilter filter = filterWithPattern("1\\.0\\.0\\.Final");

        assertTrue(filter.test(version("1.0.0.Final")));
        assertFalse(filter.test(version("1.0.0.Final-redhat-00001")));
    }

    @Test
    public void anchoredVersionPatternStillWorks() throws Exception {
        final ManifestBasedArtifactFilter filter = filterWithPattern("^1\\.0\\..*$");

        assertTrue(filter.test(version("1.0.3")));
        assertFalse(filter.test(version("2.1.0.CR1")));
    }

    private ManifestBasedArtifactFilter filterWithPattern(String pattern) throws Exception {
        final ChannelManifest manifest = new ChannelManifest("filter", null, null,
                List.of(new Stream("org.acme", "my.app", Pattern.compile(pattern))));
        final Path manifestFile = temp.newFile("filter.yaml").toPath();
        Files.writeString(manifestFile, ChannelManifestMapper.toYaml(manifest));
        return new ManifestBasedArtifactFilter(manifestFile, false);
    }

    private static ArtifactVersion version(String version) {
        return ArtifactVersion.of("org.acme", "my.app", "jar", null, version);
    }
}
