// SPDX-License-Identifier: Apache-2.0

package com.blackbuild.takt.version;

import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;

import java.time.Instant;

public abstract class VersionPolicy {

    FinalBuild finalBuild;
    private Provider<Instant> timestampProvider;
    private boolean finalSelected;

    /** Returns the build-wide, second-precision timestamp for the admitted checkout. */
    public Provider<Instant> getBuildTimestamp() {
        return timestampProvider;
    }

    void initializeBuildTimestamp(Provider<Instant> timestamp) {
        timestampProvider = timestamp;
    }

    /** Selects the final version for the expected checkout after a fresh local final preflight. */
    public void buildFinal(String commit, String line, String version) {
        if (finalSelected) {
            throw new GradleException("The final version is already selected. Call versionPolicy.buildFinal once "
                + "during root project configuration.");
        }
        finalBuild.select(commit, line, version);
        finalSelected = true;
    }

    public abstract Property<Boolean> getRequireMainRc();

    public abstract Property<Boolean> getRequireMaintenanceRc();

    interface FinalBuild {
        void select(String commit, String line, String version);
    }
}
