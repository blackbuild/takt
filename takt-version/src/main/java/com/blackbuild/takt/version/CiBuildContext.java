// SPDX-License-Identifier: Apache-2.0

package com.blackbuild.takt.version;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.provider.ProviderFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.blackbuild.takt.version.Git.HEADS;
import static com.blackbuild.takt.version.Git.TAGS;
import static com.blackbuild.takt.version.Git.git;
import static com.blackbuild.takt.version.Git.gitLines;
import static com.blackbuild.takt.version.VersionHistory.isLine;

final class CiBuildContext {

    private static final String MODE_PROPERTY = "takt.version.ci";
    private static final String PR_HEAD_ENV = "TAKT_GITHUB_PR_HEAD_SHA";
    private static final String REMOTES = "refs/remotes/";
    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-f]*[1-9a-f][0-9a-f]*");
    private static final Pattern PULL_REQUEST_MERGE_REF = Pattern.compile("refs/pull/([1-9][0-9]*)/merge");

    private CiBuildContext() {
    }

    static BuildContext resolve(Project project, String head, List<String> checkoutHistory, String primary,
                                VersionHistory history) {
        ProviderFactory providers = project.getProviders();
        String mode = providers.gradleProperty(MODE_PROPERTY).getOrElse("auto");
        switch (mode) {
            case "off":
                return null;
            case "auto", "github":
                if (!"true".equals(environment(providers, "GITHUB_ACTIONS"))) {
                    if (mode.equals("auto")) {
                        return null;
                    }
                    throw invalid("requires GITHUB_ACTIONS=true for explicit github mode.");
                }
                break;
            default:
                throw new GradleException(MODE_PROPERTY + " must be off, auto, or github.");
        }

        return resolveGitHub(project, providers, head, checkoutHistory, primary, history);
    }

    private static BuildContext resolveGitHub(Project project, ProviderFactory providers, String head,
                                             List<String> checkoutHistory, String primary, VersionHistory history) {
        String event = environment(providers, "GITHUB_EVENT_NAME");
        boolean pullRequest = "pull_request".equals(event);
        if (!pullRequest && !"push".equals(event)) {
            throw invalid("requires GITHUB_EVENT_NAME=push or pull_request. Other GitHub events are unsupported.");
        }
        String ref = environment(providers, "GITHUB_REF");
        String eventSha = environment(providers, "GITHUB_SHA");
        if (!pullRequest && ref != null && ref.startsWith(TAGS)) {
            requireEventHead(head, eventSha);
            return resolveTagPush(project, providers, head, ref.substring(TAGS.length()), history);
        }
        String branch;
        String requestId = null;
        String sourceBranch = null;
        if (pullRequest) {
            var mergeRef = PULL_REQUEST_MERGE_REF.matcher(ref == null ? "" : ref);
            if (!mergeRef.matches()) {
                throw invalid("requires GITHUB_REF=refs/pull/<id>/merge with a positive decimal ID without leading zeros.");
            }
            requestId = mergeRef.group(1);
            branch = literalPullRequestBranch(project, providers, "GITHUB_BASE_REF");
            sourceBranch = literalPullRequestBranch(project, providers, "GITHUB_HEAD_REF");
            if (!isLine(branch, primary)) {
                throw invalid("pull_request target '" + branch + "' must be the primary branch or a maintenance branch.");
            }
        } else {
            branch = pushBranch(project, providers, ref);
        }
        String sourceSha = pullRequest ? environment(providers, PR_HEAD_ENV) : null;
        if (sourceSha != null) {
            validatePullRequestSourceSha(head, sourceSha, eventSha);
        } else {
            requireEventHead(head, eventSha);
        }

        String physical = Git.namedCheckout(project, true);
        if (!pullRequest && physical != null && !physical.equals(branch)) {
            throw invalid("branch '" + branch + "' conflicts with checked-out branch '" + physical + "'.");
        }
        String assertion = providers.gradleProperty("referenceBranch").getOrNull();
        if (assertion != null && !assertion.equals(branch)) {
            String branchType = pullRequest ? "pull_request target" : "branch";
            throw invalid("referenceBranch must match the GitHub " + branchType + " '" + branch + "'.");
        }

        boolean needsFork = !pullRequest && !history.hasExactRelease() && !isLine(branch, primary);
        var refs = new HashMap<String, Git.Ref>();
        Git.Ref localEventBranch = null;
        for (Git.Ref candidate : Git.refs(project, HEADS, REMOTES)) {
            String name = candidate.name();
            boolean local = name.startsWith(HEADS);
            int branchStart = local ? HEADS.length() : name.indexOf('/', REMOTES.length()) + 1;
            if (branchStart == 0 || candidate.symbolic()) {
                continue;
            }
            String line = name.substring(branchStart);
            if (!line.equals(branch) && !(needsFork && isLine(line, primary))) {
                continue;
            }
            if (!candidate.pointsToCommit()) {
                throw invalid("ref '" + name + "' must point directly to a commit.");
            }
            if (local && line.equals(branch)) {
                // A verified source ref can remain in place when HEAD is detached.
                boolean sourceRef = line.equals(sourceBranch) && candidate.tip().equals(sourceSha);
                if (!sourceRef) {
                    localEventBranch = candidate;
                }
                continue;
            }
            Git.Ref previous = refs.putIfAbsent(line, candidate);
            if (previous != null && !previous.tip().equals(candidate.tip())) {
                throw invalid("conflicting ref tips for branch '" + line + "'.");
            }
        }

        BuildContext.PullRequest request = null;
        if (pullRequest) {
            Git.Ref tracking = refs.get(branch);
            if (tracking == null) {
                throw invalid("no direct remote-tracking ref for branch '" + branch + "'.");
            }
            var trackingHistory = gitLines(project, "rev-list", "--first-parent", tracking.tip());
            if (localEventBranch != null && !trackingHistory.contains(localEventBranch.tip())) {
                throw invalid("local branch '" + branch + "' is not on the first-parent history of the tracking ref.");
            }
            List<String> targetHistory = sourceSha == null
                ? pullRequestMergeTarget(project, head, branch, trackingHistory)
                : pullRequestSourceTarget(project, head, branch, checkoutHistory, trackingHistory);
            request = new BuildContext.PullRequest(requestId, targetHistory);
        } else {
            validatePushRefs(project, head, branch, physical, localEventBranch, refs);
        }
        if (needsFork && !refs.containsKey(primary)) {
            throw invalid("no direct lifecycle ref for primary branch '" + primary + "'.");
        }
        return new BuildContext(head, physical, branch, refs, request);
    }

    private static BuildContext resolveTagPush(Project project, ProviderFactory providers, String head,
                                               String tag, VersionHistory history) {
        String refName = environment(providers, "GITHUB_REF_NAME");
        if (refName != null && !refName.equals(tag)) {
            throw invalid("GITHUB_REF_NAME must match the tag in GITHUB_REF.");
        }
        if (!history.isDirectReleaseTagAtHead(tag)) {
            throw invalid("GITHUB_REF must name a direct annotated release tag that peels to HEAD.");
        }
        if (providers.gradleProperty("referenceBranch").isPresent()) {
            throw invalid("referenceBranch cannot be supplied for a tag push.");
        }
        return new BuildContext(head, Git.namedCheckout(project, false), null, Map.of(), null);
    }

    private static void requireEventHead(String head, String eventSha) {
        if (!head.equals(eventSha)) {
            throw invalid("GITHUB_SHA must match the full checkout HEAD SHA.");
        }
    }

    private static void validatePushRefs(Project project, String head, String branch, String physical,
                                         Git.Ref localEventBranch, Map<String, Git.Ref> refs) {
        if (physical != null && (localEventBranch == null || !localEventBranch.tip().equals(head))) {
            throw invalid("checked-out branch must be a direct local branch at HEAD.");
        }
        Git.Ref tracking = refs.get(branch);
        if (tracking == null) {
            if (physical == null) {
                throw invalid("no direct remote-tracking ref for branch '" + branch + "'.");
            }
            refs.put(branch, localEventBranch);
        } else if (!tracking.tip().equals(head) || (localEventBranch != null && !localEventBranch.tip().equals(head))) {
            var trackingPath = gitLines(project, "rev-list", "--first-parent", tracking.tip());
            if (!trackingPath.contains(head)) {
                throw invalid("HEAD is not on the first-parent history of the tracking ref for branch '" + branch + "'.");
            }
            if (localEventBranch != null && !trackingPath.contains(localEventBranch.tip())) {
                throw invalid("local branch '" + branch + "' is not on the first-parent history of the tracking ref.");
            }
        }
    }

    private static List<String> pullRequestMergeTarget(Project project, String head, String branch,
                                                       List<String> trackingHistory) {
        String[] commitAndParents = git(project, "rev-list", "--parents", "--max-count=1", head).split(" ");
        if (commitAndParents.length != 3) {
            throw invalid("pull_request checkout HEAD must be a merge commit with exactly two parents.");
        }
        int testedTargetIndex = trackingHistory.indexOf(commitAndParents[1]);
        if (testedTargetIndex < 0) {
            throw invalid("the merge's first parent is not on the first-parent history of the tracking ref "
                + "for target '" + branch + "'.");
        }
        return trackingHistory.subList(testedTargetIndex, trackingHistory.size());
    }

    private static void validatePullRequestSourceSha(String head, String sourceSha, String eventSha) {
        if (!head.equals(sourceSha)) {
            throw invalid(PR_HEAD_ENV + " must match the full checkout HEAD SHA.");
        }
        if (eventSha == null || eventSha.length() != head.length() || !OBJECT_ID.matcher(eventSha).matches()) {
            throw invalid("GITHUB_SHA must be a full pull_request event merge SHA.");
        }
        if (eventSha.equals(sourceSha)) {
            throw invalid(PR_HEAD_ENV + " must differ from the pull_request event merge SHA in GITHUB_SHA.");
        }
    }

    private static List<String> pullRequestSourceTarget(Project project, String head, String branch,
                                                        List<String> checkoutHistory, List<String> trackingHistory) {
        List<String> forks = Git.mergeBases(project, trackingHistory.get(0), head);
        if (forks.size() != 1) {
            throw invalid("pull_request source and target '" + branch + "' must have exactly one merge base.");
        }
        String fork = forks.get(0);
        int targetIndex = trackingHistory.indexOf(fork);
        if (targetIndex < 0 || !checkoutHistory.contains(fork)) {
            throw invalid("the merge base must be on the first-parent histories of both the pull_request source "
                + "and target '" + branch + "'.");
        }
        return trackingHistory.subList(targetIndex, trackingHistory.size());
    }

    private static String pushBranch(Project project, ProviderFactory providers, String ref) {
        if (ref == null || !ref.startsWith(HEADS)) {
            throw invalid("requires GITHUB_REF=refs/heads/<branch> or refs/tags/<tag> for a push.");
        }
        String branch = ref.substring(HEADS.length());
        if (!Git.isLiteralBranch(project, branch)) {
            throw invalid("GITHUB_REF must name a literal branch.");
        }
        if (!branch.equals(environment(providers, "GITHUB_REF_NAME"))) {
            throw invalid("GITHUB_REF_NAME must match the branch in GITHUB_REF.");
        }
        return branch;
    }

    private static String literalPullRequestBranch(Project project, ProviderFactory providers, String name) {
        String branch = environment(providers, name);
        if (branch == null || !Git.isLiteralBranch(project, branch)) {
            throw invalid(name + " must name a literal branch for pull_request.");
        }
        return branch;
    }

    private static String environment(ProviderFactory providers, String name) {
        return providers.environmentVariable(name).getOrNull();
    }

    private static GradleException invalid(String message) {
        return new GradleException("GitHub build context: " + message);
    }
}
