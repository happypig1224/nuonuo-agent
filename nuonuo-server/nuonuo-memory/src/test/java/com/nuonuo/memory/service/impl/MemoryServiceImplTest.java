package com.nuonuo.memory.service.impl;

import com.nuonuo.memory.dto.MemoryItemResponse;
import com.nuonuo.memory.entity.UserProfileMemoryEntity;
import com.nuonuo.memory.mapper.UserProfileMemoryMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MemoryServiceImplTest {

    @Mock
    private UserProfileMemoryMapper memoryMapper;

    private MemoryServiceImpl memoryService;

    @BeforeEach
    void setUp() {
        memoryService = new MemoryServiceImpl(memoryMapper);
    }

    @Test
    void extractAndUpsert_shouldSaveMultipleIntolerancesWithDistinctKeys() {
        when(memoryMapper.selectOne(any())).thenReturn(null);
        when(memoryMapper.insert(any(UserProfileMemoryEntity.class))).thenReturn(1);

        List<MemoryItemResponse> results = memoryService.extractAndUpsert("u-mem-1", "我酒精过敏，而且香精过敏");

        assertEquals(2, results.size());
        assertTrue(results.stream().anyMatch(r -> "INTOLERANCE_ALCOHOL".equals(r.getProfileKey())));
        assertTrue(results.stream().anyMatch(r -> "INTOLERANCE_FRAGRANCE".equals(r.getProfileKey())));
        verify(memoryMapper, times(2)).insert(any(UserProfileMemoryEntity.class));
    }

    @Test
    void extractAndUpsert_shouldSkipTombstonedFactWithoutBlockingOtherFacts() {
        UserProfileMemoryEntity tombstone = new UserProfileMemoryEntity();
        tombstone.setId(10L);
        tombstone.setUserId("u-mem-2");
        tombstone.setCategory("ALLERGY_INTOLERANCE");
        tombstone.setProfileKey("INTOLERANCE_ALCOHOL");
        tombstone.setProfileValue("酒精过敏");
        tombstone.setStatus("USER_DELETED");

        when(memoryMapper.selectOne(any())).thenReturn(tombstone).thenReturn(null);
        when(memoryMapper.insert(any(UserProfileMemoryEntity.class))).thenReturn(1);

        List<MemoryItemResponse> results = memoryService.extractAndUpsert("u-mem-2", "我酒精过敏，想美白");

        assertEquals(1, results.size());
        assertEquals("GOAL", results.get(0).getProfileKey());
        assertEquals("美白", results.get(0).getProfileValue());
        verify(memoryMapper, times(1)).insert(any(UserProfileMemoryEntity.class));
    }
}
