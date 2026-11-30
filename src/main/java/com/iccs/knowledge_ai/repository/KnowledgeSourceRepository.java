package com.iccs.knowledge_ai.repository;

import com.iccs.knowledge_ai.entity.KnowledgeSource;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface KnowledgeSourceRepository
        extends JpaRepository<KnowledgeSource, Long> {

    List<KnowledgeSource> findAllByOrderByCreatedAtDesc();

    List<KnowledgeSource> findByStatus(String status);
}