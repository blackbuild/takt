// SPDX-License-Identifier: Apache-2.0

package com.blackbuild.takt.version;

import java.util.List;
import java.util.Map;

record BuildContext(String head, String physicalBranch, String logicalBranch, Map<String, Git.Ref> refs,
                    PullRequest pullRequest) {
    BuildContext {
        refs = Map.copyOf(refs);
    }

    String versionBranch() {
        return logicalBranch != null ? logicalBranch : physicalBranch;
    }

    record PullRequest(String id, String lifecycleBranch, List<String> lifecycleHistory) {
        PullRequest {
            lifecycleHistory = List.copyOf(lifecycleHistory);
        }
    }
}
