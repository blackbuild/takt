// SPDX-License-Identifier: Apache-2.0

package com.blackbuild.takt.version;

import groovy.json.JsonException;
import groovy.json.JsonLexer;
import groovy.json.JsonSlurperClassic;
import groovy.json.JsonToken;
import groovy.json.JsonTokenType;
import org.gradle.api.GradleException;
import org.gradle.api.Project;

import java.io.StringReader;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

record GitHubStackEvent(String branch, String sha) {

    static final String PATH_ENV = "GITHUB_EVENT_PATH";

    static GitHubStackEvent read(Project project, String eventPath, String id, String trunk,
                                 String sourceRef, String sourceSha) {
        var event = readPullRequestEvent(project, eventPath);
        Object number = event.get("number");
        if (!(number instanceof Integer || number instanceof Long || number instanceof BigInteger)
            || !id.equals(number.toString())) {
            throw invalid("cumulative pull_request event number must match GITHUB_REF.");
        }
        var request = object(event.get("pull_request"));
        var stack = object(request.get("stack"));
        if (!trunk.equals(object(stack.get("base")).get("ref"))) {
            throw invalid("cumulative pull_request stack.base.ref must match GITHUB_BASE_REF.");
        }
        var source = object(request.get("head"));
        if (!sourceRef.equals(source.get("ref")) || !sourceSha.equals(source.get("sha"))) {
            throw invalid("cumulative pull_request head.ref and head.sha must match GITHUB_HEAD_REF and the merge's second parent.");
        }
        var target = object(request.get("base"));
        if (!(target.get("ref") instanceof String branch) || branch.equals(trunk) || !Git.isLiteralBranch(project, branch)) {
            throw invalid("cumulative pull_request base.ref must name a literal target branch distinct from the stack trunk.");
        }
        if (!(target.get("sha") instanceof String sha)
            || !CiBuildContext.isFullObjectId(sha, sourceSha)) {
            throw invalid("cumulative pull_request base.sha must be a full Git commit SHA.");
        }
        return new GitHubStackEvent(branch, sha);
    }

    private static Map<?, ?> readPullRequestEvent(Project project, String eventPath) {
        var providers = project.getProviders();
        Path path;
        try {
            path = Path.of(eventPath);
        } catch (InvalidPathException ignored) {
            throw invalid(PATH_ENV + " must name an absolute path to the pull_request event file.");
        }
        if (!path.isAbsolute() || !Files.isRegularFile(path)) {
            throw invalid(PATH_ENV + " must name an absolute path to the pull_request event file.");
        }
        var file = project.getLayout().file(providers.provider(path::toFile));
        String payload = providers.fileContents(file).getAsText().get();
        try {
            validateJsonTokens(payload);
            if (new JsonSlurperClassic().parseText(payload) instanceof Map<?, ?> event) {
                return event;
            }
        } catch (JsonException ignored) {
            // An event may include untrusted text. Keep its contents out of the diagnostic.
        }
        throw invalid(PATH_ENV + " must contain one valid JSON pull_request event object.");
    }

    private static void validateJsonTokens(String payload) {
        var scopes = new ArrayDeque<JsonScope>();
        JsonToken previous = null;
        var tokens = new JsonLexer(new StringReader(payload));
        while (tokens.hasNext()) {
            var token = tokens.next();
            if (scopes.isEmpty() && (previous != null || token.getType() != JsonTokenType.OPEN_CURLY)) {
                throw new JsonException("Expected one JSON object");
            }
            switch (token.getType()) {
                case OPEN_CURLY -> scopes.push(new JsonScope(JsonTokenType.CLOSE_CURLY, new HashSet<>()));
                case OPEN_BRACKET -> scopes.push(new JsonScope(JsonTokenType.CLOSE_BRACKET, Set.of()));
                case CLOSE_CURLY, CLOSE_BRACKET -> {
                    if (scopes.pop().end() != token.getType() || previous.getType() == JsonTokenType.COMMA) {
                        throw new JsonException("Invalid JSON object or array end");
                    }
                }
                case COLON -> {
                    if (previous.getType() != JsonTokenType.STRING || scopes.peek().end() != JsonTokenType.CLOSE_CURLY
                        || !scopes.peek().fields().add(previous.getValue())) {
                        throw new JsonException("Invalid or duplicate JSON field");
                    }
                }
                default -> { }
            }
            previous = token;
        }
        if (!scopes.isEmpty()) {
            throw new JsonException("Unclosed JSON object or array");
        }
    }

    private static Map<?, ?> object(Object value) {
        return value instanceof Map<?, ?> fields ? fields : Map.of();
    }

    private static GradleException invalid(String message) {
        return new GradleException("GitHub build context: " + message);
    }

    private record JsonScope(JsonTokenType end, Set<Object> fields) {}
}
