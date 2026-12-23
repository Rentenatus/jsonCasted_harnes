/* <copyright>
 * Copyright (C) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.main.calculator;

import de.jare.harness.impl.AiAnswers;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.debug.JsonDebugLevel;
import de.jare.javaparser.lite.FieldDecl;
import de.jare.javaparser.lite.JavaLiteParserService;
import de.jare.javaparser.lite.LiteCompilationUnit;
import de.jare.javaparser.lite.MethodDecl;
import de.jare.javaparser.lite.TypeDecl;
import de.jare.javaparser.lite.merge.LiteNorm;
import de.jare.jsoncasted.lang.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared payload keys and lite-AST helpers of the merge loop (wjj generator-as-model.md §6.4 e/f).
 * The jc {@code MergeAgentRequest} is transported through the WorkCache: the host (harness
 * {@code HarnessMergeAgent}) puts the texts under the {@code merge.*} keys, the loop's calculators
 * read and extend them, and the final resolved file lands in {@link #K_RESULT}.
 *
 * @author Janusch Rentenatus
 */
public final class MergeSupport {

    public static final String K_REL = "merge.rel";
    public static final String K_BASE = "merge.base";
    public static final String K_OURS = "merge.ours";
    public static final String K_THEIRS = "merge.theirs";
    public static final String K_MERGED = "merge.mergedSoFar";
    public static final String K_CONFLICTS = "merge.conflicts";
    public static final String K_CRASH = "merge.crashPaths";
    public static final String K_NOTE = "merge.note";
    public static final String K_DIAG = "merge.diag";
    public static final String K_CARD_COUNT = "merge.cardCount";
    public static final String K_CARD = "merge.card.";
    public static final String K_DECISION = "merge.decision.";
    public static final String K_APPLIED = "merge.applied";
    public static final String K_RESULT = "merge.result";
    public static final String K_FALLBACK = "merge.fallback";

    public static final String LOOP_MERGE = "merge";
    public static final String LOOP_MERGE_CARD = "merge_card";

    private MergeSupport() {
    }

    /** One OPEN conflict of the request. */
    public record Conflict(String memberKey, String rule, String detail) {
    }

    /** Lenient JSON parse (arrays allowed), null on syntax error. */
    public static JsonNode parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JsonParserService.parse(json, JsonDebugLevel.SIMPLE).getRoot();
        } catch (Exception e) {
            return null;
        }
    }

    /** Parses the {@code merge.conflicts} JSON array: {@code [{memberKey, rule, detail}, ...]}. */
    public static List<Conflict> parseConflicts(String json) {
        List<Conflict> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        JsonNode arr = parseJson(json);
        if (arr == null || !arr.isArray()) {
            return out;
        }
        for (JsonNode n : arr.asArray()) {
            var m = n.asObjectValues();
            out.add(new Conflict(AiAnswers.text(n, "memberKey", ""), AiAnswers.text(n, "rule", ""),
                    AiAnswers.text(n, "detail", "")));
        }
        return out;
    }

    /** Parses a JSON string array ({@code merge.crashPaths}). */
    public static Set<String> parseStringArray(String json) {
        Set<String> out = new LinkedHashSet<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        JsonNode arr = parseJson(json);
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr.asArray()) {
                if (n.asText() != null && !n.asText().isBlank()) {
                    out.add(n.asText());
                }
            }
        }
        return out;
    }

    /** Serializes conflicts to the {@code merge.conflicts} JSON array. */
    public static String conflictsToJson(List<? extends de.jare.javaparser.lite.merge.MergeConflict> conflicts) {
        JsonNode arr = JsonNode.arrayNode();
        for (var c : conflicts) {
            JsonNode n = JsonNode.objectNode();
            n.put("memberKey", JsonNode.stringNode(c.getMemberKey()));
            n.put("rule", JsonNode.stringNode(c.getRule().name()));
            n.put("detail", JsonNode.stringNode(c.getDetail()));
            arr.add(n);
        }
        return arr.toString();
    }

    /** Serializes a string set to a JSON array. */
    public static String stringArrayToJson(Iterable<String> values) {
        JsonNode arr = JsonNode.arrayNode();
        for (String v : values) {
            arr.add(JsonNode.stringNode(v));
        }
        return arr.toString();
    }

    /**
     * Splits a conflict member key into type path + member segment. Key format of the lite merger:
     * {@code T:class:Outer.T:class:Inner.M:method(int,)} - type segments start with {@code "T:"},
     * the member is the last dot segment (member keys themselves contain no dot).
     * Returns {typePath, member}; typePath is "" for a member of the first top-level type.
     */
    public static String[] splitKey(String memberKey) {
        if (memberKey == null || memberKey.isBlank()) {
            return new String[]{"", ""};
        }
        int lastDot = memberKey.lastIndexOf('.');
        String typePart = lastDot < 0 ? "" : memberKey.substring(0, lastDot);
        String member = lastDot < 0 ? memberKey : memberKey.substring(lastDot + 1);
        if (!typePart.contains("T:")) {
            return new String[]{typePart, member};   // plain "Type.member" form
        }
        List<String> segs = new ArrayList<>();
        int i = 0;
        while (i < typePart.length()) {
            int next = typePart.indexOf(".T:", i);
            if (next < 0) {
                segs.add(typePart.substring(i));
                break;
            }
            segs.add(typePart.substring(i, next));
            i = next + 1;
        }
        return new String[]{String.join(".", segs), member};
    }

    /** Finds a (possibly nested) type by merger path (type segments are {@code T:...} keys). */
    public static TypeDecl findType(LiteCompilationUnit unit, String typePath) {
        if (unit == null || typePath == null || typePath.isEmpty()) {
            return null;
        }
        String[] segs = typePath.split("\\.");
        List<TypeDecl> level = unit.getTypes();
        TypeDecl found = null;
        for (String seg : segs) {
            found = null;
            if (level != null) {
                for (TypeDecl t : level) {
                    if (seg.equals(LiteNorm.typeKey(t)) || seg.equals(t.getName())) {
                        found = t;
                        break;
                    }
                }
            }
            if (found == null) {
                return null;
            }
            level = found.getNestedTypes();
        }
        return found;
    }

    /**
     * Finds a member node by conflict key ({@code Type.M:method(int)} / {@code Type.field} /
     * {@code Outer.Inner}). Returns the {@link MethodDecl}, {@link FieldDecl} or {@link TypeDecl}.
     */
    public static Object findMember(LiteCompilationUnit unit, String memberKey) {
        if (unit == null || memberKey == null || memberKey.isBlank()) {
            return null;
        }
        String[] km = splitKey(memberKey);
        String typePath = km[0];
        String member = km[1];
        TypeDecl t = typePath.isEmpty() ? (unit.getTypes() != null && !unit.getTypes().isEmpty()
                ? unit.getTypes().get(0) : null) : findType(unit, typePath);
        if (t == null) {
            return null;
        }
        if (t.getMethods() != null) {
            for (MethodDecl m : t.getMethods()) {
                if (member.equals(LiteNorm.methodKey(m)) || member.equals(m.getName())) {
                    return m;
                }
            }
        }
        if (t.getFields() != null) {
            for (FieldDecl f : t.getFields()) {
                if (member.equals(LiteNorm.fieldKey(f)) || member.equals(f.getName())) {
                    return f;
                }
            }
        }
        if (t.getNestedTypes() != null) {
            for (TypeDecl n : t.getNestedTypes()) {
                if (member.equals(LiteNorm.typeKey(n)) || member.equals(n.getName())) {
                    return n;
                }
            }
        }
        return null;
    }

    /** Source snippet of one member (for the conflict cards); "" when not found. */
    public static String memberSnippet(LiteCompilationUnit unit, String src, String memberKey) {
        if (unit == null || src == null) {
            return "";
        }
        Object node = findMember(unit, memberKey);
        if (node instanceof MethodDecl m) {
            int from = Math.max(0, Math.min(m.getSignatureStart(), src.length()));
            int to = Math.max(from, Math.min(m.getBodyEnd(), src.length()));
            return src.substring(from, to);
        }
        if (node instanceof FieldDecl f) {
            int from = Math.max(0, Math.min(f.getOffset(), src.length()));
            int nl = src.indexOf('\n', from);
            int to = nl < 0 ? Math.min(from + 160, src.length()) : Math.min(nl, src.length());
            return src.substring(from, to);
        }
        if (node instanceof TypeDecl t) {
            int from = Math.max(0, Math.min(t.getStartOffset(), src.length()));
            int to = Math.max(from, Math.min(t.getBodyEnd(), src.length()));
            return src.substring(from, to);
        }
        return "";
    }

    /**
     * Replaces the member addressed by {@code memberKey} in {@code unit} with {@code newNode}
     * (a MethodDecl/FieldDecl/TypeDecl of another unit). Returns true when replaced.
     */
    public static boolean replaceMember(LiteCompilationUnit unit, String memberKey, Object newNode) {
        if (unit == null || memberKey == null || newNode == null) {
            return false;
        }
        String[] km = splitKey(memberKey);
        String typePath = km[0];
        String member = km[1];
        TypeDecl t = typePath.isEmpty() ? (unit.getTypes() != null && !unit.getTypes().isEmpty()
                ? unit.getTypes().get(0) : null) : findType(unit, typePath);
        if (t == null) {
            return false;
        }
        if (newNode instanceof MethodDecl mn && t.getMethods() != null) {
            for (int i = 0; i < t.getMethods().size(); i++) {
                MethodDecl m = t.getMethods().get(i);
                if (member.equals(LiteNorm.methodKey(m)) || member.equals(m.getName())) {
                    t.getMethods().set(i, mn);
                    return true;
                }
            }
        }
        if (newNode instanceof FieldDecl fn && t.getFields() != null) {
            for (int i = 0; i < t.getFields().size(); i++) {
                FieldDecl f = t.getFields().get(i);
                if (member.equals(LiteNorm.fieldKey(f)) || member.equals(f.getName())) {
                    t.getFields().set(i, fn);
                    return true;
                }
            }
        }
        if (newNode instanceof TypeDecl tn && t.getNestedTypes() != null) {
            for (int i = 0; i < t.getNestedTypes().size(); i++) {
                TypeDecl n = t.getNestedTypes().get(i);
                if (member.equals(LiteNorm.typeKey(n)) || member.equals(n.getName())) {
                    t.getNestedTypes().set(i, tn);
                    return true;
                }
            }
        }
        return false;
    }

    /** Parses a COMBINE member snippet by wrapping it in a dummy class and extracting the member. */
    public static Object parseMemberSnippet(String mergedText) {
        LiteCompilationUnit w = JavaLiteParserService.parse("class __MergeWrap {\n" + mergedText + "\n}\n");
        if (w.getTypes() == null || w.getTypes().isEmpty()) {
            return null;
        }
        TypeDecl t = w.getTypes().get(0);
        if (t.getMethods() != null && !t.getMethods().isEmpty()) {
            return t.getMethods().get(0);
        }
        if (t.getFields() != null && !t.getFields().isEmpty()) {
            return t.getFields().get(0);
        }
        if (t.getNestedTypes() != null && !t.getNestedTypes().isEmpty()) {
            return t.getNestedTypes().get(0);
        }
        return null;
    }
}
