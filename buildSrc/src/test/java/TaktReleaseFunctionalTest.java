// SPDX-License-Identifier: Apache-2.0

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaktReleaseFunctionalTest {
    private static final List<String> POMS = List.of("generatePomFileForPluginMavenPublication",
        ":takt-version:generatePomFileForProjectVersionPluginMarkerMavenPublication",
        ":takt-ide:generatePomFileForIdePluginMarkerMavenPublication");

    @TempDir
    Path checkout;

    @BeforeEach
    void createCheckout() throws Exception {
        Path suite = Path.of(System.getProperty("takt.suiteDirectory"));
        for (String file : System.getProperty("takt.suiteFiles").split(",")) {
            copy(suite, Path.of(file));
        }
        try (var files = Files.walk(suite.resolve("buildSrc/src/main"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                copy(suite, suite.relativize(file));
            }
        }
        git("init", "-b", "main");
        git("add", ".");
        git("commit", "-m", "Release build scripts");
        git("tag", "-a", "stage/0.2.0/candidate", "-m", "Start qualification");
        git("commit", "--allow-empty", "-m", "Qualified source");
    }

    @Test
    void finalPreflightSelectsBothImplementationsAndTheirMarkers() throws Exception {
        git("tag", "-a", "v0.2.0-rc.1", "-m", "Qualified candidate");
        var tasks = new ArrayList<>(POMS);
        tasks.addAll(List.of(":canRelease", "--configuration-cache"));
        var runner = release("0.2.0", git("rev-parse", "HEAD"), "main", tasks);
        var refs = git("show-ref", "--head");

        assertTrue(runner.build().getOutput().contains("Configuration cache entry stored."));
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache."));

        assertPublicationVersions("0.2.0");
        assertEquals(refs, git("show-ref", "--head"));
        assertEquals("", git("status", "--porcelain"));
        git("tag", "-d", "v0.2.0-rc.1");
        assertFailure(runner, "requires annotated tag 'v0.2.0-rc.1'");
    }

    @Test
    void candidateUsesTheFirstParentDistanceForBothPublications() throws Exception {
        git("switch", "-c", "side", "HEAD^");
        Files.writeString(checkout.resolve("side.txt"), "Merged work");
        git("add", "side.txt");
        git("commit", "-m", "Merged from side");
        git("switch", "main");
        git("merge", "--no-ff", "side", "-m", "Merge side");
        assertCandidatePublications("0.2.0-rc.2", "main");

        git("tag", "-a", "v0.2.0-rc.2", "-m", "Qualified candidate");
        assertFailure(release("0.2.0-rc.2", git("rev-parse", "HEAD"), "main",
            List.of("publishAllPublicationsToCentralBundleRepository", "-Pversion.stage=candidate", "-x", ":canRelease")),
            "Local tag 'v0.2.0-rc.2' already exists");
    }

    @Test
    void candidateRejectsASymbolicReleaseLine() throws Exception {
        String head = git("rev-parse", "HEAD");
        git("symbolic-ref", "refs/heads/release/9.9.x", "refs/heads/main");
        git("symbolic-ref", "HEAD", "refs/heads/release/9.9.x");

        assertFailure(release("0.2.0-rc.1", head, "release/9.9.x", List.of(":canRelease", "-Pversion.stage=candidate")),
            "Check out the named release line");
    }

    @Test
    void candidateUsesTheMaintenanceCutAfterLifecycleAdoption() throws Exception {
        git("tag", "-a", "version-policy/1", "-m", "Adopt lifecycle");
        git("tag", "-a", "stage/0.2.0/cut", "-m", "Cut maintenance line");
        git("switch", "-c", "release/0.2.x");

        assertCandidatePublications("0.2.0-rc.0", "release/0.2.x");
    }

    @Test
    void candidateUsesThePreviousFinalForTheNextMaintenancePatch() throws Exception {
        git("tag", "-a", "v0.2.0-rc.1", "-m", "Qualified candidate");
        git("tag", "-a", "v0.2.0", "-m", "Released maintenance baseline");
        git("switch", "-c", "release/0.2.x");
        git("commit", "--allow-empty", "-m", "First maintenance patch candidate");

        assertCandidatePublications("0.2.1-rc.1", "release/0.2.x");
    }

    @Test
    void finalRejectsMismatchedExpectationsAndUnsuitableCheckouts() throws Exception {
        String head = git("rev-parse", "HEAD");
        git("tag", "-a", "v0.2.0-rc.1", "-m", "Qualified candidate");

        assertFailure(release("0.2.0", git("rev-parse", "HEAD^"), "main", POMS), "must match the full HEAD SHA");
        assertFailure(release("0.2.0", head, "release/0.2.x", POMS), "does not match checked-out branch 'main'");
        assertFailure(release("0.2.1", head, "main", POMS), "must match current canRelease final proposal '0.2.0'");
        Files.writeString(checkout.resolve("untracked.txt"), "Dirty checkout");
        assertFailure(release("0.2.0", head, "main", POMS), "dirty");
        Files.delete(checkout.resolve("untracked.txt"));
        git("switch", "--detach");
        assertFailure(release("0.2.0", head, "main", POMS), "Check out the named release line");
        git("switch", "main");
        git("tag", "-d", "v0.2.0-rc.1");
        git("tag", "v0.2.0-rc.1");
        assertFailure(release("0.2.0", head, "main", POMS), "must be annotated");
    }

    @Test
    void candidateRejectsWrongIdentityAndRequiresNamedCheckout() throws Exception {
        String head = git("rev-parse", "HEAD");
        var tasks = List.of(":printVersion", "-Pversion.stage=candidate");
        assertFailure(release("0.2.0-rc.0", head, "main", tasks), "Git selected '0.2.0-rc.1'");
        assertFailure(release("0.2.0-rc.1", git("rev-parse", "HEAD^"), "main", tasks), "must match the full HEAD SHA");
        assertFailure(release("0.2.0-rc.1", head, "release/0.2.x", tasks), "Check out the named release line");
        Files.writeString(checkout.resolve("untracked.txt"), "Dirty checkout");
        assertFailure(release("0.2.0-rc.1", head, "main", tasks), "must match the clean Git candidate version");
        Files.delete(checkout.resolve("untracked.txt"));
        git("switch", "--detach");
        assertFailure(release("0.2.0-rc.1", head, "main", List.of(":printVersion", "-Pversion.stage=candidate",
            "-PreferenceBranch=main")), "Check out the named release line");
        git("switch", "main");
        git("tag", "-d", "stage/0.2.0/candidate");
        assertFailure(release("0.2.0-rc.1", head, "main", tasks), "Git selected '0.1.0-dev.2+" + head + "'");
    }

    @Test
    void ordinaryBuildKeepsItsGitIdentityAndCannotStageSignOrSubmitARelease() throws Exception {
        git("tag", "-d", "stage/0.2.0/candidate");
        String ordinaryVersion = "0.1.0-dev.2+" + git("rev-parse", "HEAD");
        var result = gradle(List.of(":printVersion", "--quiet")).build();
        assertEquals(ordinaryVersion, result.getOutput().strip());

        git("tag", "-a", "stage/0.2.0/candidate", "HEAD^", "-m", "Start qualification");
        git("tag", "-a", "v0.2.0-rc.1", "-m", "Qualified candidate");
        assertFailure(gradle(List.of(":printVersion", "-Ptakt.releaseVersion=0.1.1")), "Supply takt.releaseVersion");
        assertFailure(gradle(List.of("publishAllPublicationsToCentralBundleRepository")), "not found");
        assertFailure(gradle(List.of(":takt-version:signPluginMavenPublication")), "Signing requires an explicit Takt release request");
        assertFailure(gradle(List.of(":takt-ide:publishPlugins", "-x", ":takt-ide:signPluginMavenPublication",
            "-x", ":takt-ide:signIdePluginMarkerMavenPublication")),
            "Plugin Portal publication requires an explicit final Takt release request");
    }

    private void assertCandidatePublications(String version, String line) throws Exception {
        var tasks = new ArrayList<>(POMS);
        tasks.addAll(List.of(":canRelease", "-Pversion.stage=candidate"));
        release(version, git("rev-parse", "HEAD"), line, tasks).build();
        assertPublicationVersions(version);
    }

    private void assertFailure(GradleRunner runner, String diagnostic) {
        String output = runner.buildAndFail().getOutput();
        assertTrue(output.contains(diagnostic), output);
    }

    private void copy(Path source, Path relative) throws IOException {
        Path target = checkout.resolve(relative);
        Files.createDirectories(target.getParent());
        Files.copy(source.resolve(relative), target);
    }

    private void assertPublicationVersions(String version) throws Exception {
        assertVersion("takt-version", "pluginMaven", version);
        assertVersion("takt-ide", "pluginMaven", version);
        assertVersion("takt-version", "projectVersionPluginMarkerMaven", version);
        assertVersion("takt-ide", "idePluginMarkerMaven", version);
    }

    private void assertVersion(String module, String publication, String version) throws Exception {
        Path pom = checkout.resolve(module + "/build/publications/" + publication + "/pom-default.xml");
        Element project = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        var versions = project.getElementsByTagName("version");
        assertEquals(publication.equals("pluginMaven") ? 1 : 2, versions.getLength(), pom.toString());
        for (int i = 0; i < versions.getLength(); i++) {
            assertEquals(version, versions.item(i).getTextContent(), pom.toString());
        }
    }

    private GradleRunner release(String version, String commit, String line, List<String> tasks) {
        var arguments = new ArrayList<>(tasks);
        arguments.addAll(List.of("-Ptakt.releaseVersion=" + version, "-Ptakt.releaseCommit=" + commit,
            "-Ptakt.releaseLine=" + line));
        return gradle(arguments);
    }

    private GradleRunner gradle(List<String> arguments) {
        var options = new ArrayList<>(arguments);
        options.addAll(List.of("--offline", "--max-workers=2",
            "-Porg.gradle.java.installations.paths=" + System.getProperty("takt.testJava17")));
        return GradleRunner.create().withProjectDir(checkout.toFile())
            .withTestKitDir(Path.of(System.getProperty("takt.testKitHome")).toFile())
            .withEnvironment(fixtureEnvironment())
            .withArguments(options);
    }

    private Map<String, String> fixtureEnvironment() {
        return Map.of("PATH", System.getenv("PATH"), "JAVA_HOME", System.getProperty("java.home"),
            "GRADLE_RO_DEP_CACHE", Path.of(System.getProperty("takt.gradleUserHome"), "caches").toString(),
            "GIT_CONFIG_NOSYSTEM", "1", "GIT_CONFIG_GLOBAL", "/dev/null");
    }

    private String git(String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Takt Fixture", "-c", "user.email=takt@example.invalid",
            "-c", "maintenance.auto=false"));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).directory(checkout.toFile()).redirectErrorStream(true);
        builder.environment().clear();
        builder.environment().putAll(fixtureEnvironment());
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output.strip();
    }
}
