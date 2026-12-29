// SPDX-License-Identifier: Apache-2.0

package com.blackbuild.takt.version;

import groovy.json.JsonException;
import groovy.json.JsonLexer;
import groovy.json.JsonSlurperClassic;
import org.gradle.api.GradleException;
import org.gradle.api.Project;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

record GitHubStackEvent(String branch, String sha) {

    static final String PATH_ENV = "GITHUB_EVENT_PATH";
    private static final Pattern JSON_TOKEN = Pattern.compile(
        "\\G[ \\r\\n\\t]*(\"(?:[^\"\\\\\\x00-\\x1f]|\\\\(?:[\"\\\\/bfnrt]|u[0-9a-fA-F]{4}))*+\""
            + "|-?(?:0|[1-9][0-9]*+)(?:\\.[0-9]++)?+(?:[eE][+-]?[0-9]++)?+(?![.eE+0-9-])"
            + "|true|false|null|[{}\\[\\]:,])");
    private static final Pattern JSON_WHITESPACE = Pattern.compile("[ \\r\\n\\t]*");

    static GitHubStackEvent read(Project project, String eventPath, String id, String trunk,
                                 String sourceRef, String sourceSha) {
        var event = readPullRequestEvent(project, eventPath);
        Object number = event.get("number");
        if (!(number instanceof Integer || number instanceof Long || number instanceof BigInteger)
            || !id.equals(number.toString())) {
            throw invalid("native stack pull_request event number must match GITHUB_REF.");
        }
        var request = object(event.get("pull_request"));
        var stack = object(request.get("stack"));
        if (!trunk.equals(object(stack.get("base")).get("ref"))) {
            throw invalid("native stack pull_request stack.base.ref must match GITHUB_BASE_REF.");
        }
        var source = object(request.get("head"));
        if (!sourceRef.equals(source.get("ref")) || !sourceSha.equals(source.get("sha"))) {
            throw invalid("native stack pull_request head.ref and head.sha must match GITHUB_HEAD_REF and the merge's second parent.");
        }
        var target = object(request.get("base"));
        if (!(target.get("ref") instanceof String branch) || branch.equals(trunk) || !Git.isLiteralBranch(project, branch)) {
            throw invalid("native stack pull_request base.ref must name a literal target branch distinct from the stack trunk.");
        }
        if (!(target.get("sha") instanceof String sha) || sha.length() != sourceSha.length()) {
            throw invalid("native stack pull_request base.sha must be a full Git commit SHA.");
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
        try {
            byte[] contents = providers.fileContents(file).getAsBytes().get();
            String payload = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(contents)).toString();
            validateJsonTokens(payload);
            if (new JsonSlurperClassic().parseText(payload) instanceof Map<?, ?> event) {
                return event;
            }
        } catch (CharacterCodingException | JsonException ignored) {
            // An event may include untrusted text. Keep its contents out of the diagnostic.
        }
        throw invalid(PATH_ENV + " must contain one valid JSON pull_request event object.");
    }

    private static void validateJsonTokens(String payload) {
        var scopes = new ArrayDeque<JsonScope>();
        String previous = "";
        var tokens = JSON_TOKEN.matcher(payload);
        int end = 0;
        // The Groovy object parser accepts duplicate fields and some malformed lexical forms.
        while (tokens.find()) {
            String token = tokens.group(1);
            char kind = token.charAt(0);
            if (scopes.isEmpty() && (end != 0 || kind != '{')) {
                throw new JsonException("Expected one JSON object");
            }
            switch (kind) {
                case '{' -> scopes.push(new JsonScope('}', new HashSet<>()));
                case '[' -> scopes.push(new JsonScope(']', Set.of()));
                case '}', ']' -> {
                    if (scopes.pop().end() != kind || previous.equals(",")) {
                        throw new JsonException("Invalid JSON object or array end");
                    }
                }
                case ':' -> {
                    if (!previous.startsWith("\"") || scopes.peek().end() != '}'
                        || !scopes.peek().fields().add(JsonLexer.unescape(previous))) {
                        throw new JsonException("Invalid or duplicate JSON field");
                    }
                }
                default -> { }
            }
            previous = token;
            end = tokens.end();
        }
        if (end == 0 || !scopes.isEmpty() || !JSON_WHITESPACE.matcher(payload).region(end, payload.length()).matches()) {
            throw new JsonException("Invalid JSON payload");
        }
    }

    private static Map<?, ?> object(Object value) {
        return value instanceof Map<?, ?> fields ? fields : Map.of();
    }

    private static GradleException invalid(String message) {
        return new GradleException("GitHub build context: " + message);
    }

    private record JsonScope(char end, Set<String> fields) {}
}
