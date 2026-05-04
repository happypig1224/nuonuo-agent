package com.nuonuo.chat.service.impl;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.common.config.LlmProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.*;

@Component
public class MilvusKnowledge implements CommandLineRunner {
    static final class Passage {
        private final String id;
        private final String passage;
        private final String source;

        @JsonCreator
        Passage(@JsonProperty("id") String id,
                @JsonProperty("passage") String passage,
                @JsonProperty("source") String source) {
            this.id = id;
            this.passage = passage;
            this.source = source;
        }

        /** 按值比较：导入阶段依赖它做同 ID 冲突检测与同内容去重 */
        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Passage that)) {
                return false;
            }
            return Objects.equals(id, that.id)
                    && Objects.equals(passage, that.passage)
                    && Objects.equals(source, that.source);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, passage, source);
        }

        String id() {
            return id;
        }

        String passage() {
            return passage;
        }

        String source() {
            return source;
        }
    }
    private static final Logger log = LoggerFactory.getLogger(MilvusKnowledge.class);
    private static final String MODEL = "BAAI/bge-m3";
    private static final int DIMENSION = 1024;
    private final RestClient embedding;
    private final RestClient milvus;
    private final ObjectMapper mapper;
    private final String collection;
    private final double threshold;
    private final String importFile;

    public MilvusKnowledge(LlmProperties llm, ObjectMapper mapper,
            @Value("${nuonuo.rag.endpoint:http://127.0.0.1:19530}") String endpoint,
            @Value("${nuonuo.rag.collection:nuonuo_skincare_bgem3_v1}") String collection,
            @Value("${nuonuo.rag.min-score:0.50}") double threshold,
            @Value("${nuonuo.rag.import-file:}") String importFile) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(15000);
        this.embedding = RestClient.builder().requestFactory(factory).baseUrl(llm.getBaseUrl())
                .defaultHeader("Authorization", "Bearer " + llm.getApiKey()).build();
        this.milvus = RestClient.builder().requestFactory(factory).baseUrl(endpoint).build();
        this.mapper = mapper;
        this.collection = collection;
        this.threshold = threshold;
        this.importFile = importFile;
    }

    JsonNode vector(String text) {
        JsonNode response = embedding.post().uri("/embeddings").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", MODEL, "input", text)).retrieve().body(JsonNode.class);
        JsonNode values = response.required("data").required(0).required("embedding");
        if (!values.isArray() || values.size() != DIMENSION) throw new IllegalStateException("Embedding dimension mismatch");
        return values;
    }

    private JsonNode call(String operation, Map<String, Object> fields) {
        return call(collection, operation, fields);
    }

    JsonNode call(String target, String operation, Map<String, Object> fields) {
        var request = new HashMap<>(fields);
        request.put("collectionName", target);
        JsonNode response = milvus.post().uri("/v2/vectordb/" + operation).contentType(MediaType.APPLICATION_JSON)
                .body(request).retrieve().body(JsonNode.class);
        if (response.required("code").asInt() != 0) throw new IllegalStateException(operation + ": " + response.path("message").asText());
        return response.path("data");
    }

    List<Passage> retrieve(String question) {
        JsonNode hits = call("entities/search", Map.of("data", List.of(vector(question.strip())),
                "annsField", "vector", "limit", 3, "consistencyLevel", "Strong",
                "outputFields", List.of("id", "passage", "source")));
        var results = new ArrayList<Passage>();
        for (JsonNode hit : hits) {
            double score = hit.required("distance").asDouble();
            if (score >= threshold) {
                results.add(new Passage(hit.required("id").asText(), hit.required("passage").asText(), hit.required("source").asText()));
                log.debug("Milvus hit {} score {}", hit.get("id"), score);
            }
        }
        return results;
    }

    @Override
    public void run(String... args) throws Exception {
        if (importFile.isBlank()) return;
        var passages = new TreeMap<String, Passage>();
        var seen = new HashSet<Passage>();
        for (String line : Files.readAllLines(Path.of(importFile))) {
            if (line.isBlank()) continue;
            Passage raw = mapper.readValue(line, Passage.class);
            String text = Normalizer.normalize(raw.passage(), Normalizer.Form.NFKC).replaceAll("(?U)\\s+", " ").strip();
            URI source = URI.create(raw.source().strip()).normalize();
            if (text.isEmpty() || !raw.id().matches("[a-zA-Z0-9_-]{1,64}") ||
                    !"https".equals(source.getScheme()) || source.getHost() == null)
                throw new IllegalArgumentException("Invalid knowledge record: " + raw.id());
            Passage cleaned = new Passage(raw.id(), text, source.toString());
            Passage prior = passages.putIfAbsent(raw.id(), cleaned);
            if (prior != null && !prior.equals(cleaned)) throw new IllegalArgumentException("Conflicting knowledge ID: " + raw.id());
        }
        var rows = new ArrayList<Map<String, Object>>();
        for (Passage passage : passages.values()) {
            if (!seen.add(new Passage("", passage.passage(), passage.source()))) continue;
            rows.add(Map.of("id", passage.id(), "passage", passage.passage(), "source", passage.source(),
                    "vector", vector(passage.passage())));
        }
        if (rows.isEmpty()) throw new IllegalArgumentException("Empty knowledge corpus");
        if (!call("collections/has", Map.of()).required("has").asBoolean()) {
            call("collections/create", Map.of("dimension", DIMENSION, "metricType", "COSINE",
                    "idType", "VarChar", "params", Map.of("max_length", "64")));
        }
        call("entities/upsert", Map.of("data", rows));
        log.info("Indexed {} passages in {}", rows.size(), collection);
    }
}
