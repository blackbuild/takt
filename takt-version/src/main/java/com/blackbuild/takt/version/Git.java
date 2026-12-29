// SPDX-License-Identifier: Apache-2.0

package com.blackbuild.takt.version;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.process.ExecOutput;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

final class Git {

    static final String HEADS = "refs/heads/";
    static final String REMOTES = "refs/remotes/";
    static final String TAGS = "refs/tags/";

    private Git() {
    }

    static String namedCheckout(Project project, boolean direct) {
        ExecOutput output = direct
            ? tryGit(project, "symbolic-ref", "--quiet", "--no-recurse", "HEAD")
            : tryGit(project, "symbolic-ref", "--quiet", "HEAD");
        int status = output.getResult().get().getExitValue();
        if (status == 0) {
            String ref = output.getStandardOutput().getAsText().get().trim();
            if (!ref.startsWith(HEADS)) {
                throw new GradleException("Git HEAD must point to a branch under refs/heads/ or be detached.");
            }
            return ref.substring(HEADS.length());
        }
        if (status != 1) {
            throw new GradleException("Git symbolic-ref failed while determining the checkout branch.");
        }
        return null;
    }

    static boolean isLiteralBranch(Project project, String branch) {
        return !branch.isEmpty() && !branch.startsWith("refs/") && !branch.startsWith("-")
            && !branch.equals("HEAD") && !branch.equals("@")
            && branch.chars().noneMatch(c -> c < 0x20 || c == 0x7f || Character.isWhitespace(c) || Character.isSpaceChar(c))
            && tryGit(project, "check-ref-format", HEADS + branch).getResult().get().getExitValue() == 0;
    }

    static ExecOutput tryGit(Project project, String... arguments) {
        List<String> commandLine = new ArrayList<>();
        commandLine.add("git");
        commandLine.addAll(Arrays.asList(arguments));

        return project.getProviders().exec(spec -> {
            spec.setWorkingDir(project.getRootDir());
            spec.environment("GIT_NO_LAZY_FETCH", "1");
            spec.environment("GIT_ALLOW_PROTOCOL", "");
            spec.commandLine(commandLine);
            spec.setIgnoreExitValue(true);
        });
    }

    static String git(Project project, String... arguments) {
        ExecOutput output = tryGit(project, arguments);
        if (output.getResult().get().getExitValue() != 0) {
            throw new GradleException("Git " + arguments[0] + " failed while reading version history.");
        }
        return output.getStandardOutput().getAsText().get().trim();
    }

    static Provider<Instant> committerTime(Project project, String commit) {
        ExecOutput output = tryGit(project, "show", "-s", "--no-notes", "--no-show-signature", "--format=%ct", commit, "--");
        return output.getResult().zip(output.getStandardOutput().getAsText(), (result, text) -> {
            if (result.getExitValue() != 0) {
                throw new GradleException("Git show failed while reading the build timestamp for " + commit + ".");
            }
            try {
                return Instant.ofEpochSecond(Long.parseLong(text.trim()));
            } catch (NumberFormatException e) {
                throw new GradleException("Git show returned an invalid committer timestamp for " + commit + ".", e);
            }
        });
    }

    static List<String> gitLines(Project project, String... arguments) {
        String output = git(project, arguments);
        return output.isEmpty() ? List.of() : output.lines().toList();
    }

    static List<String> mergeBases(Project project, String revision, String head) {
        ExecOutput output = tryGit(project, "merge-base", "--all", revision, head);
        int exitCode = output.getResult().get().getExitValue();
        String standardOutput = output.getStandardOutput().getAsText().get().trim();
        if (exitCode == 1 && standardOutput.isEmpty()) {
            return List.of();
        }
        if (exitCode != 0) {
            throw new GradleException("Git merge-base failed while resolving a lifecycle fork.");
        }
        return standardOutput.lines().toList();
    }

    static List<Ref> refs(Project project, String... patterns) {
        var arguments = new ArrayList<>(List.of("for-each-ref",
            "--format=%(refname)%09%(symref)%09%(objecttype)%09%(objectname)"));
        arguments.addAll(List.of(patterns));
        return gitLines(project, arguments.toArray(String[]::new)).stream().map(row -> {
            String[] fields = row.split("\t", -1);
            return new Ref(fields[0], !fields[1].isEmpty(), fields[2], fields[3]);
        }).toList();
    }

    static void requireMaintenanceOwnership(Project project, String branch, String commit) {
        String archive = TAGS + branch;
        var matching = refs(project, HEADS, REMOTES, archive).stream()
            .filter(ref -> archive.equals(ref.name()) || (!ref.symbolic() && branch.equals(ref.branchName()))).toList();
        if (matching.stream().noneMatch(ref -> archive.equals(ref.name()))) {
            checkUnlistedArchive(project, archive);
        }
        if (matching.isEmpty()) {
            throw new GradleException("No maintenance ownership evidence for '" + branch + "'. Supply a direct branch ref "
                + "or the annotated archive '" + archive + "'.");
        }
        var checkedTips = new HashSet<String>();
        for (Ref ref : matching) {
            String tip;
            if (archive.equals(ref.name())) {
                tip = maintenanceArchiveTip(project, ref);
            } else {
                if (!ref.pointsToCommit()) {
                    throw new GradleException("Maintenance ref '" + ref.name() + "' must point directly to a commit.");
                }
                tip = ref.tip();
            }
            if (checkedTips.add(tip) && !gitLines(project, "rev-list", "--first-parent", tip).contains(commit)) {
                throw new GradleException("Maintenance ref '" + ref.name() + "' does not contain " + commit
                    + " on its first-parent history.");
            }
        }
    }

    private static void checkUnlistedArchive(Project project, String archive) {
        // for-each-ref can omit a dangling symbolic ref.
        int status = tryGit(project, "symbolic-ref", "--quiet", "--no-recurse", archive).getResult().get().getExitValue();
        if (status == 0) {
            throw invalidArchiveType(archive);
        }
        if (status != 1) {
            throw new GradleException("Maintenance archive '" + archive + "' could not be read.");
        }
    }

    private static String maintenanceArchiveTip(Project project, Ref ref) {
        if (ref.symbolic() || !ref.objectType().equals("tag")) {
            throw invalidArchiveType(ref.name());
        }
        String commit = peelToCommit(project, ref.tip());
        if (commit == null) {
            throw new GradleException("Maintenance archive '" + ref.name() + "' must peel to a commit.");
        }
        return commit;
    }

    private static GradleException invalidArchiveType(String archive) {
        return new GradleException("Maintenance archive '" + archive + "' must be a direct annotated tag.");
    }

    static String peelToCommit(Project project, String objectId) {
        ExecOutput peeled = tryGit(project, "rev-parse", "--verify", objectId + "^{commit}");
        return peeled.getResult().get().getExitValue() == 0 ? peeled.getStandardOutput().getAsText().get().trim() : null;
    }

    record Ref(String name, boolean symbolic, String objectType, String tip) {
        boolean pointsToCommit() {
            return objectType.equals("commit");
        }

        String branchName() {
            if (name.startsWith(HEADS)) {
                return name.substring(HEADS.length());
            }
            int delimiter = name.startsWith(REMOTES) ? name.indexOf('/', REMOTES.length()) : -1;
            return delimiter < 0 ? null : name.substring(delimiter + 1);
        }
    }
}
