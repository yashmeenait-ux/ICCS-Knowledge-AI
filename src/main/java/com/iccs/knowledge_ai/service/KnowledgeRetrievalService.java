package com.iccs.knowledge_ai.service;

import dev.langchain4j.model.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class KnowledgeRetrievalService {
    private static final Logger log = LoggerFactory.getLogger(KnowledgeRetrievalService.class);
    private static final Pattern TABLE_MARKER = Pattern.compile("\\[Table: ([^\\]\\n]{1,200})\\]");
    private static final int CACHE_LIMIT = 128;
    private final Map<String, String> embeddingCache = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(128, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > CACHE_LIMIT;
                }
            });
    private final JdbcTemplate jdbcTemplate;
    private final EmbeddingModel embeddingModel;

    @Value("${knowledge.max-results:12}")
    private int maxResults = 12;
    @Value("${knowledge.min-score:0.35}")
    private double minScore = 0.35;
    @Value("${knowledge.retrieval.candidate-limit:150}")
    private int candidateLimit = 150;
    @Value("${knowledge.retrieval.semantic-weight:0.65}")
    private double semanticWeight = 0.65;
    @Value("${knowledge.table-expansion.enabled:true}")
    private boolean tableExpansionEnabled = true;
    @Value("${knowledge.table-expansion.max-chunks-per-table:16}")
    private int tableSiblingLimit = 16;
    @Value("${knowledge.table-expansion.max-total:30}")
    private int tableExpansionMaxTotal = 30;

    @Value("${knowledge.retrieval.neighbor-radius:2}")
    private int neighborRadius = 2;
    @Value("${knowledge.retrieval.neighbor-limit:6}")
    private int neighborLimit = 6;

    public KnowledgeRetrievalService(JdbcTemplate jdbcTemplate, EmbeddingModel embeddingModel) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingModel = embeddingModel;
    }

    @Value("${knowledge.retrieval.multi-query-max-results:48}")
    private int multiQueryMaxResults = 48;

    public List<SearchResult> search(String question) {
        return searchBase(question, false);
    }

    // Search the complete request and up to three focused queries. Expand only
    // after merging anchors, so a single table cannot consume every query slot.
    public List<SearchResult> searchAll(List<String> queries) {
        if (queries == null || queries.isEmpty()) return List.of();
        Map<String, String> unique = new LinkedHashMap<>();
        for (String query : queries) {
            if (query == null || query.isBlank()) continue;
            unique.putIfAbsent(query.strip().toLowerCase(Locale.ROOT), query.strip());
            if (unique.size() >= 4) break;
        }
        if (unique.isEmpty()) return List.of();
        if (unique.size() == 1) return search(unique.values().iterator().next());
        long start = System.nanoTime();
        List<List<SearchResult>> ranked = new ArrayList<>();
        for (String query : unique.values()) ranked.add(searchBase(query, true));
        int budget = Math.max(4, Math.min(multiQueryMaxResults, 200));
        int anchorBudget = Math.min(budget, Math.max(unique.size(), Math.min(24, budget / 2)));
        Map<Long, SearchResult> anchors = new LinkedHashMap<>();
        // Round-robin by query rank; raw scores from different queries are not comparable.
        int depth = ranked.stream().mapToInt(List::size).max().orElse(0);
        for (int i = 0; i < depth && anchors.size() < anchorBudget; i++) {
            for (List<SearchResult> list : ranked) {
                if (anchors.size() >= anchorBudget) break;
                if (i < list.size()) anchors.putIfAbsent(list.get(i).chunkId(), list.get(i));
            }
        }
        List<SearchResult> base = List.copyOf(anchors.values());
        List<SearchResult> expanded = tableExpansionEnabled ? expandTables(base, budget) : base;
        expanded = expandNeighbors(base, expanded, budget);
        log.info("Multi-query retrieval | queries={} | anchors={} | sources={} | chunks={} | total={}ms",
                unique.size(), base.size(), expanded.stream().map(SearchResult::sourceId).distinct().count(),
                expanded.size(), elapsed(start));
        return expanded;
    }

    private List<SearchResult> searchBase(String question, boolean anchorsOnly) {
        if (question == null || question.isBlank()) return List.of();
        long start = System.nanoTime();
        String query = question.strip();
        String vector = embeddingCache.get(query);
        boolean cacheHit = vector != null;
        if (!cacheHit) {
            vector = toVector(embeddingModel.embed(query).content().vector());
            if (query.length() <= 2000) embeddingCache.put(query, vector);
        }
        long embeddingMs = elapsed(start);
        int limit = Math.max(1, Math.min(maxResults, 100));
        int candidates = Math.max(limit, Math.min(candidateLimit, 2000));
        double weight = Double.isFinite(semanticWeight) ? Math.max(0, Math.min(1, semanticWeight)) : 0.65;
        double threshold = Double.isFinite(minScore) ? Math.max(-1, Math.min(1, minScore)) : 0.35;
        String sql = """
            WITH query_terms AS (
                SELECT to_tsquery('english', COALESCE((
                    SELECT string_agg(quote_literal(term), ' | ')
                    FROM unnest(tsvector_to_array(to_tsvector('english', ?))) AS terms(term)

                ), '')) AS keyword_query
            ), semantic_candidates AS (
                SELECT kc.id
                FROM knowledge_chunks kc JOIN knowledge_sources ks ON ks.id = kc.source_id
                WHERE ks.status = 'READY' AND kc.embedding IS NOT NULL
                ORDER BY kc.embedding <=> CAST(? AS vector)
                LIMIT ?
            ), keyword_candidates AS (
                SELECT kc.id
                FROM knowledge_chunks kc JOIN knowledge_sources ks ON ks.id = kc.source_id
                CROSS JOIN query_terms qt
                WHERE ks.status = 'READY' AND to_tsvector('english', kc.content) @@ qt.keyword_query
                ORDER BY ts_rank_cd(to_tsvector('english', kc.content), qt.keyword_query) DESC, kc.id
                LIMIT ?
            ), candidates AS (
                SELECT id FROM semantic_candidates UNION SELECT id FROM keyword_candidates
            ), ranked AS (
                SELECT kc.id, kc.source_id, ks.title, ks.file_name, kc.chunk_index, kc.content,
                    COALESCE(1 - (kc.embedding <=> CAST(? AS vector)), 0) AS semantic_score,
                    ts_rank_cd(to_tsvector('english', kc.content), qt.keyword_query, 32) AS keyword_score,
                    CASE WHEN ? <> '' AND strpos(replace(lower(concat_ws(' ', ks.title, ks.file_name)), '_', ' '), ?) > 0
                        THEN 0.12 ELSE 0.0 END AS policy_boost,
                    COALESCE((SELECT AVG(CASE WHEN lower(kc.content) ~ ('(^|[^[:alnum:]])' || lower(token) || '([^[:alnum:]]|$)')
                        THEN 1.0 ELSE 0.0 END)
                        FROM unnest(string_to_array(?, '|')) AS ids(token)), 0) AS identifier_score
                FROM candidates c JOIN knowledge_chunks kc ON kc.id = c.id
                JOIN knowledge_sources ks ON ks.id = kc.source_id CROSS JOIN query_terms qt
                WHERE ks.status = 'READY'
            )
            SELECT *, semantic_score * ? + LEAST(keyword_score * 4.0, 1.0) * ? + identifier_score * 0.15 + policy_boost AS final_score
            FROM ranked WHERE semantic_score >= ? OR keyword_score > 0
            ORDER BY final_score DESC, id LIMIT ?
            """;
        String policy = preferredPolicy(query);
        long sqlStart = System.nanoTime();
        List<SearchResult> base = jdbcTemplate.query(sql,
            (rs, n) -> new SearchResult(rs.getLong("id"), rs.getLong("source_id"),
                rs.getString("title"), rs.getString("file_name"), rs.getInt("chunk_index"),
                rs.getString("content"), rs.getDouble("final_score")),
            query, vector, candidates, candidates, vector, policy, policy, identifiers(query), weight, 1-weight, threshold, Math.min(candidates, limit * 4));
        base = diversify(base, limit);
        long sqlMs = elapsed(sqlStart);
        if (anchorsOnly) return base;
        List<SearchResult> results = tableExpansionEnabled ? expandTables(base, tableExpansionMaxTotal) : base;
        results = expandNeighbors(base, results, tableExpansionMaxTotal);
        log.info("Retrieval | embedding={}ms | cacheHit={} | search={}ms | expansion={}ms | base={} | totalChunks={} | total={}ms",
            embeddingMs, cacheHit, sqlMs, elapsed(sqlStart)-sqlMs, base.size(), results.size(), elapsed(start));
        return results;
    }

    // Soft diversity: reserve a few slots for distinct sources with comparable
    // relevance, then fill remaining slots by the original global ranking.
    private List<SearchResult> diversify(List<SearchResult> ranked, int limit) {
        if (ranked.isEmpty()) return List.of();
        Map<Long, SearchResult> selected = new LinkedHashMap<>();
        Set<Long> sources = new HashSet<>();
        double floor = ranked.get(0).score() - 0.15;
        int reserve = Math.max(1, limit / 3);
        for (SearchResult result : ranked) {
            if (selected.size() >= reserve || result.score() < floor) break;
            if (sources.add(result.sourceId())) selected.put(result.chunkId(), result);
        }
        for (SearchResult result : ranked) {
            if (selected.size() >= limit) break;
            selected.putIfAbsent(result.chunkId(), result);
        }
        return List.copyOf(selected.values());
    }

    // Soft preference only: never filter out other policies.
    private String preferredPolicy(String query) {
        String q = query.toLowerCase(Locale.ROOT);
        Map<String, String> rules = new LinkedHashMap<>();
        rules.put("holiday", "\\b(holiday|holidays)\\b");
        rules.put("attendance", "\\b(attendance|biometric|punch|working hours|shift|late marks)\\b");
        rules.put("leave", "\\b(leave|leaves|sick days)\\b");
        rules.put("travel", "\\b(travel|reimbursement|conveyance)\\b");
        rules.put("internal", "\\b(ijp|internal job posting)\\b");
        rules.put("mobile", "\\b(mobile phone|mobile usage)\\b");
        rules.put("employee referral", "\\bemployee referral\\b");
        rules.put("client referral", "\\bclient referral\\b");
        String match = "";
        for (var rule : rules.entrySet()) {
            if (Pattern.compile(rule.getValue()).matcher(q).find()) {
                if (!match.isEmpty()) return ""; // cross-policy request
                match = rule.getKey();
            }
        }
        return match;
    }

    private record TableKey(Long sourceId, String marker) {}
    private List<SearchResult> expandTables(List<SearchResult> base, int maxTotal) {
        if (base.isEmpty()) return base;
        Map<Long, SearchResult> merged = new LinkedHashMap<>();
        Map<TableKey, SearchResult> anchors = new LinkedHashMap<>();
        for (SearchResult r : base) {
            merged.put(r.chunkId(), r);
            if (r.content() == null) continue;
            var matcher = TABLE_MARKER.matcher(r.content());
            while (matcher.find()) anchors.putIfAbsent(new TableKey(r.sourceId(), matcher.group()), r);
        }
        int total = Math.max(base.size(), Math.min(maxTotal, 200) - Math.max(0, Math.min(neighborLimit, 30)));
        int perTable = Math.max(0, Math.min(tableSiblingLimit, 100));
        if (anchors.isEmpty() || perTable == 0 || merged.size() >= total) return List.copyOf(merged.values());
        // One database round trip. Exact marker matching avoids LIKE wildcard ambiguity.
        String values = String.join(",", Collections.nCopies(anchors.size(), "(CAST(? AS bigint), CAST(? AS text), CAST(? AS integer), CAST(? AS double precision), CAST(? AS integer))"));
        List<Object> args = new ArrayList<>();
        int order = 0;
        for (var entry : anchors.entrySet()) {
            args.add(entry.getKey().sourceId()); args.add(entry.getKey().marker());
            args.add(entry.getValue().chunkIndex()); args.add(entry.getValue().score()); args.add(order++);
        }
        args.add(perTable);
        String sql = """
            WITH anchors(source_id, marker, anchor_index, anchor_score, anchor_order) AS (VALUES %s)
            SELECT s.*, a.anchor_score, a.anchor_order
            FROM anchors a CROSS JOIN LATERAL (
                SELECT kc.id, kc.source_id, ks.title, ks.file_name, kc.chunk_index, kc.content,
                    ROW_NUMBER() OVER (ORDER BY CASE WHEN kc.chunk_index=a.anchor_index THEN 1 ELSE 0 END, ABS(CAST(kc.chunk_index AS bigint)-a.anchor_index), kc.chunk_index, kc.id) AS sibling_rank
                FROM knowledge_chunks kc JOIN knowledge_sources ks ON ks.id=kc.source_id
                WHERE kc.source_id=a.source_id AND ks.status='READY' AND strpos(kc.content,a.marker)>0
                ORDER BY CASE WHEN kc.chunk_index=a.anchor_index THEN 1 ELSE 0 END, ABS(CAST(kc.chunk_index AS bigint)-a.anchor_index), kc.chunk_index, kc.id LIMIT ?
            ) s ORDER BY s.sibling_rank, a.anchor_order
            """.formatted(values);
        List<SearchResult> siblings = jdbcTemplate.query(sql,
            (rs,n) -> new SearchResult(rs.getLong("id"), rs.getLong("source_id"), rs.getString("title"),
                rs.getString("file_name"), rs.getInt("chunk_index"), rs.getString("content"), rs.getDouble("anchor_score")*0.9), args.toArray());
        for (SearchResult sibling : siblings) {
            if (merged.size() >= total) break;
            merged.putIfAbsent(sibling.chunkId(), sibling);
        }
        return List.copyOf(merged.values());
    }

    // Preserve mixed alphanumeric identifiers as an additional ranking signal.
    private String identifiers(String query) {
        var matcher = Pattern.compile("[\\p{L}]+[-_/]?[0-9]+(?:[-_/][0-9]+)*").matcher(query);
        Set<String> tokens = new LinkedHashSet<>();
        while (matcher.find() && tokens.size() < 20) tokens.add(matcher.group());
        return String.join("|", tokens);
    }

    // Retrieve nearby passages for conditions and exceptions, without crossing sources.
    private List<SearchResult> expandNeighbors(List<SearchResult> base, List<SearchResult> current, int maxTotal) {
        int radius = Math.max(0, Math.min(neighborRadius, 5));
        int total = Math.max(base.size(), Math.min(maxTotal, 200));
        int allowance = Math.min(Math.max(0, Math.min(neighborLimit, 30)), total - current.size());
        if (base.isEmpty() || radius == 0 || allowance <= 0) return current;
        Map<Long, SearchResult> merged = new LinkedHashMap<>();
        for (SearchResult result : current) merged.put(result.chunkId(), result);
        String values = String.join(",", Collections.nCopies(base.size(),
            "(CAST(? AS bigint), CAST(? AS integer), CAST(? AS double precision), CAST(? AS integer))"));
        List<Object> args = new ArrayList<>();
        int order = 0;
        for (SearchResult anchor : base) {
            args.add(anchor.sourceId()); args.add(anchor.chunkIndex());
            args.add(anchor.score()); args.add(order++);
        }
        args.add(radius);
        args.add(radius);
        String sql = """
            WITH anchors(source_id, anchor_index, anchor_score, anchor_order) AS (VALUES %s)
            SELECT kc.id, kc.source_id, ks.title, ks.file_name, kc.chunk_index, kc.content,
                   a.anchor_score * 0.8 AS final_score
            FROM anchors a JOIN knowledge_chunks kc ON kc.source_id=a.source_id
            JOIN knowledge_sources ks ON ks.id=kc.source_id
            WHERE ks.status='READY' AND kc.chunk_index<>a.anchor_index
              AND kc.chunk_index BETWEEN a.anchor_index - ? AND a.anchor_index + ?
            ORDER BY ABS(CAST(kc.chunk_index AS bigint)-a.anchor_index), a.anchor_order, kc.id
            """.formatted(values);
        List<SearchResult> neighbors = jdbcTemplate.query(sql,
            (rs,n) -> new SearchResult(rs.getLong("id"), rs.getLong("source_id"), rs.getString("title"),
                rs.getString("file_name"), rs.getInt("chunk_index"), rs.getString("content"), rs.getDouble("final_score")),
            args.toArray());
        int added = 0;
        for (SearchResult neighbor : neighbors) {
            if (added >= allowance) break;
            if (merged.putIfAbsent(neighbor.chunkId(), neighbor) == null) added++;
        }
        return List.copyOf(merged.values());
    }

    private String toVector(float[] vector) {
        if (vector == null || vector.length != 384) throw new IllegalStateException("Expected 384-dimensional embedding");
        StringBuilder builder = new StringBuilder("[");
        boolean nonzero = false;
        for (int i=0; i<vector.length; i++) {
            if (!Float.isFinite(vector[i])) throw new IllegalStateException("Non-finite embedding");
            nonzero |= vector[i] != 0;
            if (i>0) builder.append(',');
            builder.append(vector[i]);
        }
        if (!nonzero) throw new IllegalStateException("Zero embedding");
        return builder.append(']').toString();
    }
    private long elapsed(long start) { return (System.nanoTime()-start)/1_000_000; }
    public record SearchResult(Long chunkId, Long sourceId, String title, String fileName,
                               int chunkIndex, String content, double score) {}
}