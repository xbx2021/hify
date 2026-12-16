package com.hify.knowledge.util;

import java.util.ArrayList;
import java.util.List;

/**
 * 递归字符切分器：按分隔符优先级逐级切分，尽量在语义边界断开。
 * 针对中文友好：分隔符包含中文标点；token 用混合估算（中文≈1.5 token/字，英文≈0.25 token/字符）。
 */
public final class TextSplitter {

    /** 分隔符优先级：段落 → 换行 → 句 → 中文标点 → 英文标点 → 空格 */
    private static final String[] SEPARATORS = {
            "\n\n", "\n", "。", "！", "？", ". ", "；", "; ", "，", ", ", "、", " ", ""
    };

    private TextSplitter() {}

    /**
     * @param text        原文
     * @param chunkTokens 每片目标 token 数
     * @param overlap     相邻分片重叠 token 数
     * @return 分片文本列表
     */
    public static List<String> split(String text, int chunkTokens, int overlap) {
        List<String> result = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return result;
        }
        String normalized = text.replace("\r\n", "\n").replace("\r", "\n").strip();
        int chunkChars = Math.max(64, tokensToChars(chunkTokens));
        // overlap=0 必须真正为 0：不能直接套 tokensToChars（其 32 字符下限会让 0 变成 32）
        int overlapChars = overlap <= 0 ? 0 : tokensToChars(overlap);

        List<String> pieces = recursiveSplit(normalized, chunkChars, 0);

        // 合并过短片段 + 施加重叠
        // 重叠必须取「刚切出去那一片」的尾部：先 flush 当前片，再用该片尾部开启下一片。
        // 旧实现把 tail 提前算进 candidate，导致重叠内容错片传播（如第三片混入第一片尾部）。
        StringBuilder buffer = new StringBuilder();
        for (String piece : pieces) {
            if (piece == null || piece.isBlank()) continue;
            if (buffer.length() > 0 && buffer.length() + piece.length() > chunkChars) {
                String flushed = buffer.toString().strip();
                if (!flushed.isEmpty()) {
                    result.add(flushed);
                }
                buffer.setLength(0);
                // 只重叠上一片的尾部，且不超过半片，避免短片段反复叠加导致内容膨胀
                if (overlapChars > 0 && !result.isEmpty()) {
                    String prev = result.get(result.size() - 1);
                    buffer.append(lastChars(prev, Math.min(overlapChars, prev.length() / 2)));
                }
            }
            buffer.append(piece);
        }
        if (buffer.length() > 0) {
            String last = buffer.toString().strip();
            if (!last.isEmpty() && (result.isEmpty() || !result.get(result.size() - 1).equals(last))) {
                result.add(last);
            }
        }
        return result;
    }

    /** 递归切分：找到第一个能切出合理块的分隔符 */
    private static List<String> recursiveSplit(String text, int chunkChars, int sepIndex) {
        List<String> out = new ArrayList<>();
        if (text.length() <= chunkChars || sepIndex >= SEPARATORS.length) {
            if (!text.isBlank()) out.add(text);
            return out;
        }
        String sep = SEPARATORS[sepIndex];
        String[] parts;
        if (sep.isEmpty()) {
            // 兜底：按字符硬切
            parts = hardCut(text, chunkChars);
        } else {
            parts = text.split(java.util.regex.Pattern.quote(sep), -1);
            if (parts.length <= 1) {
                return recursiveSplit(text, chunkChars, sepIndex + 1);
            }
        }
        StringBuilder buffer = new StringBuilder();
        for (String part : parts) {
            if (part.isBlank()) continue;
            if (part.length() > chunkChars) {
                if (buffer.length() > 0) {
                    out.add(buffer.toString().strip());
                    buffer.setLength(0);
                }
                out.addAll(recursiveSplit(part, chunkChars, sepIndex + 1));
            } else {
                if (buffer.length() + part.length() + sep.length() > chunkChars) {
                    out.add(buffer.toString().strip());
                    buffer.setLength(0);
                }
                if (buffer.length() > 0) buffer.append(sep);
                buffer.append(part);
            }
        }
        if (buffer.length() > 0) {
            String last = buffer.toString().strip();
            if (!last.isEmpty()) out.add(last);
        }
        return out;
    }

    private static String[] hardCut(String text, int size) {
        int n = (text.length() + size - 1) / size;
        String[] parts = new String[n];
        for (int i = 0; i < n; i++) {
            parts[i] = text.substring(i * size, Math.min((i + 1) * size, text.length()));
        }
        return parts;
    }

    /** token 上限换算成字符上限（保守：中文 1.5 token/字 → 字符数≈token/1.5，向下取整并留余量） */
    private static int tokensToChars(int tokens) {
        return Math.max(32, (int) (tokens / 1.3));
    }

    private static int estimateChars(String s) {
        return s.length();
    }

    /** 中文友好的 token 估算：CJK 1.5，其余 0.25 */
    public static int estimateTokens(String s) {
        if (s == null || s.isEmpty()) return 0;
        double tokens = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            tokens += Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN ? 1.5 : 0.25;
        }
        return Math.max(1, (int) Math.ceil(tokens));
    }

    private static String lastChars(String s, int n) {
        if (n <= 0 || s.length() <= n) return s;
        return s.substring(s.length() - n);
    }
}
