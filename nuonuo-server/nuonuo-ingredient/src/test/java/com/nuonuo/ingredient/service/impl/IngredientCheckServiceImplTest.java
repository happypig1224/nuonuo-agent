package com.nuonuo.ingredient.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.ingredient.dto.IngredientCheckResponse;
import com.nuonuo.ingredient.dto.IngredientCheckResponse.ConflictDetail;
import com.nuonuo.ingredient.entity.IngredientAuditLogEntity;
import com.nuonuo.ingredient.entity.IngredientConflictRuleEntity;
import com.nuonuo.ingredient.entity.IngredientDictEntity;
import com.nuonuo.ingredient.mapper.IngredientAuditLogMapper;
import com.nuonuo.ingredient.mapper.IngredientConflictRuleMapper;
import com.nuonuo.ingredient.mapper.IngredientDictMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 成分配伍禁忌四层纵深防御单元测试。
 *
 * <p>覆盖第 1 层单体精准查表、第 2 层大类理化推断、第 3 层保守守卫、第 4 层异步审计，
 * 以及规则快照加载容错、严重度排序与 Micrometer 拦截埋点。
 */
@ExtendWith(MockitoExtension.class)
class IngredientCheckServiceImplTest {

    private static final String CAT_HIGH_ACID = "HIGH_ACID";
    private static final String CAT_RETINOIDS = "RETINOIDS";
    private static final String CAT_METAL_PEPTIDE = "METAL_PEPTIDE";
    private static final String CAT_GENTLE = "GENTLE_HYDRATOR";
    private static final String CAT_WHITENING = "WHITENING";
    private static final String BLOCK_COUNTER = "nuonuo.guardrail.block.count";

    @Mock
    private IngredientDictMapper dictMapper;

    @Mock
    private IngredientConflictRuleMapper ruleMapper;

    @Mock
    private IngredientAuditLogMapper auditLogMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private SimpleMeterRegistry meterRegistry;

    /**
     * 按用例所需的字典与规则快照装配被测服务，避免共享桩造成无用桩告警。
     */
    private IngredientCheckServiceImpl newService(
            List<IngredientDictEntity> dicts,
            List<IngredientConflictRuleEntity> rules) {
        when(dictMapper.selectList(null)).thenReturn(dicts);
        when(ruleMapper.selectList(null)).thenReturn(rules);

        IngredientCheckServiceImpl service =
                new IngredientCheckServiceImpl(dictMapper, ruleMapper, auditLogMapper, objectMapper);
        meterRegistry = new SimpleMeterRegistry();
        ReflectionTestUtils.setField(service, "meterRegistry", meterRegistry);
        service.reloadRules();
        return service;
    }

    private IngredientDictEntity dict(String cn, String en, String category) {
        return dict(cn, en, category, null);
    }

    private IngredientDictEntity dict(String cn, String en, String category, String aliasJson) {
        IngredientDictEntity entity = new IngredientDictEntity();
        entity.setInciNameCn(cn);
        entity.setInciNameEn(en);
        entity.setCategory(category);
        entity.setAliasNames(aliasJson);
        return entity;
    }

    private IngredientConflictRuleEntity singleRule(String a, String b, String level) {
        IngredientConflictRuleEntity rule = new IngredientConflictRuleEntity();
        rule.setRuleLevel("SINGLE");
        rule.setIngredientA(a);
        rule.setIngredientB(b);
        rule.setConflictLevel(level);
        rule.setRiskMechanism("叠加刺激导致屏障受损");
        rule.setHandlingAdvice("分早晚错峰使用");
        return rule;
    }

    private IngredientConflictRuleEntity categoryRule(String catA, String catB, String level) {
        IngredientConflictRuleEntity rule = new IngredientConflictRuleEntity();
        rule.setRuleLevel("CATEGORY");
        rule.setCategoryA(catA);
        rule.setCategoryB(catB);
        rule.setConflictLevel(level);
        rule.setRiskMechanism("强酸环境破坏金属螯合键导致多肽水解失活");
        rule.setHandlingAdvice("间隔 30 分钟或分早晚使用");
        return rule;
    }

    // ------------------------------------------------------------------
    // 第 1 层：单体精准查表
    // ------------------------------------------------------------------

    @Test
    void checkShouldReturnStrictForbidWhenSingleRuleHit() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("水杨酸", "Salicylic Acid", CAT_HIGH_ACID),
                        dict("视黄醇", "Retinol", CAT_RETINOIDS)),
                List.of(singleRule("水杨酸", "视黄醇", "STRICT_FORBID")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "我在用水杨酸和视黄醇");

        assertEquals(1, response.getConflicts().size());
        ConflictDetail detail = response.getConflicts().get(0);
        assertEquals("SINGLE", detail.getRuleLevel());
        assertEquals("STRICT_FORBID", detail.getConflictLevel());
        assertTrue(detail.getPair().contains("水杨酸"));
        assertTrue(detail.getPair().contains("视黄醇"));
        assertTrue(detail.getPair().contains(" + "));
        assertEquals("叠加刺激导致屏障受损", detail.getRiskMechanism());
        assertEquals("分早晚错峰使用", detail.getHandlingAdvice());
        assertTrue(response.getMatchedIngredients().containsAll(List.of("水杨酸", "视黄醇")));
        assertFalse(response.isRequiresConservativeGuard());
    }

    @Test
    void checkShouldReturnCautionWhenSingleRuleIsCautionLevel() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("烟酰胺", "Niacinamide", CAT_WHITENING),
                        dict("抗坏血酸", "Ascorbic Acid", CAT_WHITENING)),
                List.of(singleRule("烟酰胺", "抗坏血酸", "CAUTION")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "烟酰胺搭配抗坏血酸美白");

        assertEquals(1, response.getConflicts().size());
        assertEquals("CAUTION", response.getConflicts().get(0).getConflictLevel());
        assertEquals("SINGLE", response.getConflicts().get(0).getRuleLevel());
    }

    @Test
    void checkShouldMatchIngredientByEnglishNameAndAlias() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("水杨酸", "Salicylic Acid", CAT_HIGH_ACID, "[\"BHA\",\"柳酸\"]"),
                        dict("视黄醇", "Retinol", CAT_RETINOIDS)),
                List.of(singleRule("水杨酸", "视黄醇", "STRICT_FORBID")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "手里有一支 BHA 精华和 Retinol 晚霜");

        assertEquals(2, response.getMatchedIngredients().size());
        assertTrue(response.getMatchedIngredients().containsAll(List.of("水杨酸", "视黄醇")));
        assertEquals("STRICT_FORBID", response.getConflicts().get(0).getConflictLevel());
    }

    @Test
    void checkShouldReturnNoConflictWhenOnlyOneIngredientMatched() {
        IngredientCheckServiceImpl service = newService(
                List.of(dict("玻尿酸", "Hyaluronic Acid", CAT_GENTLE)),
                List.of(singleRule("水杨酸", "视黄醇", "STRICT_FORBID")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "我只用了玻尿酸");

        assertTrue(response.getConflicts().isEmpty());
        assertEquals(List.of("玻尿酸"), response.getMatchedIngredients());
        assertFalse(response.isRequiresConservativeGuard());
    }

    // ------------------------------------------------------------------
    // 第 2 层：大类与理化机理推断
    // ------------------------------------------------------------------

    @Test
    void checkShouldInferCategoryConflictWhenAcidMeetsPeptide() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("壬二酸", "Azelaic Acid", CAT_HIGH_ACID),
                        dict("蓝铜胜肽", "Copper Tripeptide", CAT_METAL_PEPTIDE)),
                List.of(categoryRule(CAT_HIGH_ACID, CAT_METAL_PEPTIDE, "CAUTION")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "壬二酸和蓝铜胜肽可以一起用吗");

        assertEquals(1, response.getConflicts().size());
        ConflictDetail detail = response.getConflicts().get(0);
        assertEquals("CATEGORY", detail.getRuleLevel());
        assertEquals("CAUTION", detail.getConflictLevel());
        assertTrue(detail.getPair().contains("壬二酸(" + CAT_HIGH_ACID + ")"));
        assertTrue(detail.getPair().contains("蓝铜胜肽(" + CAT_METAL_PEPTIDE + ")"));
        assertEquals("强酸环境破坏金属螯合键导致多肽水解失活", detail.getRiskMechanism());
        assertFalse(response.isRequiresConservativeGuard());
    }

    @Test
    void checkShouldReportBothLayersWhenSingleAndCategoryRulesHit() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("水杨酸", "Salicylic Acid", CAT_HIGH_ACID),
                        dict("视黄醇", "Retinol", CAT_RETINOIDS)),
                List.of(
                        singleRule("水杨酸", "视黄醇", "STRICT_FORBID"),
                        categoryRule(CAT_HIGH_ACID, CAT_RETINOIDS, "CAUTION")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "水杨酸和视黄醇一起刷");

        assertEquals(2, response.getConflicts().size());
        assertEquals("SINGLE", response.getConflicts().get(0).getRuleLevel());
        assertEquals("CATEGORY", response.getConflicts().get(1).getRuleLevel());
    }

    @Test
    void checkShouldReturnNoConflictWhenSameCategoryHasNoRule() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("玻尿酸", "Hyaluronic Acid", CAT_GENTLE),
                        dict("神经酰胺", "Ceramide", CAT_GENTLE)),
                List.of(categoryRule(CAT_HIGH_ACID, CAT_METAL_PEPTIDE, "CAUTION")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "玻尿酸和神经酰胺一起打底");

        assertTrue(response.getConflicts().isEmpty());
        assertFalse(response.isRequiresConservativeGuard());
    }

    // ------------------------------------------------------------------
    // 第 3 层：模型上下文医学保守守卫
    // ------------------------------------------------------------------

    @Test
    void checkShouldRequireConservativeGuardWhenMultipleActivesHaveNoRule() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("烟酰胺", "Niacinamide", CAT_WHITENING),
                        dict("熊果苷", "Arbutin", CAT_WHITENING)),
                List.of());

        IngredientCheckResponse response = service.check("u-1", "s-1", "我用了烟酰胺和熊果苷");

        assertTrue(response.isRequiresConservativeGuard());
        assertNotNull(response.getGuardNotice());
        assertTrue(response.getGuardNotice().contains("耳后点涂测试"));
    }

    @Test
    void checkShouldSkipGuardWhenOnlyOneActivePresent() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("烟酰胺", "Niacinamide", CAT_WHITENING),
                        dict("玻尿酸", "Hyaluronic Acid", CAT_GENTLE)),
                List.of());

        IngredientCheckResponse response = service.check("u-1", "s-1", "烟酰胺叠玻尿酸");

        assertFalse(response.isRequiresConservativeGuard());
        assertNull(response.getGuardNotice());
    }

    @Test
    void checkShouldSkipGuardWhenConflictAlreadyBlocked() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("水杨酸", "Salicylic Acid", CAT_HIGH_ACID),
                        dict("视黄醇", "Retinol", CAT_RETINOIDS)),
                List.of(singleRule("水杨酸", "视黄醇", "STRICT_FORBID")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "水杨酸和视黄醇");

        assertFalse(response.isRequiresConservativeGuard());
        assertNull(response.getGuardNotice());
    }

    // ------------------------------------------------------------------
    // 第 4 层：异步审计哨兵
    // ------------------------------------------------------------------

    @Test
    void checkShouldWriteAuditLogWithPendingStatusWhenGuardTriggered() throws Exception {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("烟酰胺", "Niacinamide", CAT_WHITENING),
                        dict("壬二酸", "Azelaic Acid", CAT_HIGH_ACID)),
                List.of());

        service.check("u-42", "s-99", "烟酰胺和壬二酸一起涂");

        ArgumentCaptor<IngredientAuditLogEntity> captor =
                ArgumentCaptor.forClass(IngredientAuditLogEntity.class);
        verify(auditLogMapper, timeout(2000)).insert(captor.capture());

        IngredientAuditLogEntity saved = captor.getValue();
        assertEquals("PENDING", saved.getAuditStatus());
        assertEquals("u-42", saved.getUserId());
        assertEquals("s-99", saved.getSessionId());

        List<String> names = objectMapper.readValue(saved.getIngredientNames(), List.class);
        assertTrue(names.containsAll(List.of("烟酰胺", "壬二酸")));

        List<String> categories = objectMapper.readValue(saved.getCategoryTags(), List.class);
        assertTrue(categories.containsAll(List.of(CAT_WHITENING, CAT_HIGH_ACID)));
    }

    @Test
    void checkShouldFallbackSessionIdWhenSessionMissing() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("烟酰胺", "Niacinamide", CAT_WHITENING),
                        dict("壬二酸", "Azelaic Acid", CAT_HIGH_ACID)),
                List.of());

        service.check("u-42", "  ", "烟酰胺和壬二酸一起涂");

        ArgumentCaptor<IngredientAuditLogEntity> captor =
                ArgumentCaptor.forClass(IngredientAuditLogEntity.class);
        verify(auditLogMapper, timeout(2000)).insert(captor.capture());
        assertEquals("direct_check", captor.getValue().getSessionId());
    }

    @Test
    void checkShouldDeduplicateCategoryTagsInAuditLog() throws Exception {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("烟酰胺", "Niacinamide", CAT_WHITENING),
                        dict("熊果苷", "Arbutin", CAT_WHITENING),
                        dict("传明酸", "Tranexamic Acid", CAT_WHITENING)),
                List.of());

        service.check("u-42", "s-1", "烟酰胺、熊果苷和传明酸");

        ArgumentCaptor<IngredientAuditLogEntity> captor =
                ArgumentCaptor.forClass(IngredientAuditLogEntity.class);
        verify(auditLogMapper, timeout(2000)).insert(captor.capture());

        List<String> categories = objectMapper.readValue(captor.getValue().getCategoryTags(), List.class);
        assertEquals(List.of(CAT_WHITENING), categories);
    }

    // ------------------------------------------------------------------
    // 规则快照加载与容错
    // ------------------------------------------------------------------

    @Test
    void reloadRulesShouldTolerateMalformedAliasJson() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("水杨酸", "Salicylic Acid", CAT_HIGH_ACID, "{非法 JSON"),
                        dict("视黄醇", "Retinol", CAT_RETINOIDS)),
                List.of(singleRule("水杨酸", "视黄醇", "STRICT_FORBID")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "水杨酸和视黄醇");

        assertEquals(1, response.getConflicts().size());
        assertEquals("STRICT_FORBID", response.getConflicts().get(0).getConflictLevel());
    }

    @Test
    void checkShouldRejectRequestWhenRuleSnapshotIsEmpty() {
        IngredientCheckServiceImpl service = newService(List.of(), List.of());

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.check("u-1", "s-1", "水杨酸和视黄醇"));
        assertTrue(ex.getMessage().contains("not ready"));
    }

    @Test
    void reloadRulesShouldIgnoreIncompleteRuleRows() {
        IngredientConflictRuleEntity incompleteSingle = singleRule("水杨酸", null, "STRICT_FORBID");
        IngredientConflictRuleEntity incompleteCategory = categoryRule(CAT_HIGH_ACID, null, "CAUTION");

        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("水杨酸", "Salicylic Acid", CAT_HIGH_ACID),
                        dict("视黄醇", "Retinol", CAT_RETINOIDS)),
                List.of(incompleteSingle, incompleteCategory));

        IngredientCheckResponse response = service.check("u-1", "s-1", "水杨酸和视黄醇");

        assertTrue(response.getConflicts().isEmpty());
        assertTrue(response.isRequiresConservativeGuard());
    }

    // ------------------------------------------------------------------
    // 严重度排序与拦截埋点
    // ------------------------------------------------------------------

    @Test
    void checkShouldSortStrictForbidBeforeCaution() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("烟酰胺", "Niacinamide", CAT_WHITENING),
                        dict("蓝铜胜肽", "Copper Tripeptide", CAT_METAL_PEPTIDE),
                        dict("壬二酸", "Azelaic Acid", CAT_HIGH_ACID)),
                List.of(
                        singleRule("烟酰胺", "蓝铜胜肽", "CAUTION"),
                        singleRule("壬二酸", "蓝铜胜肽", "STRICT_FORBID")));

        IngredientCheckResponse response = service.check("u-1", "s-1", "烟酰胺、蓝铜胜肽和壬二酸");

        assertEquals(2, response.getConflicts().size());
        assertEquals("STRICT_FORBID", response.getConflicts().get(0).getConflictLevel());
        assertEquals("CAUTION", response.getConflicts().get(1).getConflictLevel());
    }

    @Test
    void checkShouldIncrementBlockCounterTaggedByLayerAndSeverity() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("水杨酸", "Salicylic Acid", CAT_HIGH_ACID),
                        dict("视黄醇", "Retinol", CAT_RETINOIDS)),
                List.of(singleRule("水杨酸", "视黄醇", "STRICT_FORBID")));

        service.check("u-1", "s-1", "水杨酸和视黄醇");

        assertEquals(1.0D, meterRegistry.counter(BLOCK_COUNTER,
                "layer", "SINGLE", "severity", "STRICT_FORBID").count());
    }

    @Test
    void checkShouldIncrementGuardNoticeCounterWhenGuardTriggered() {
        IngredientCheckServiceImpl service = newService(
                List.of(
                        dict("烟酰胺", "Niacinamide", CAT_WHITENING),
                        dict("壬二酸", "Azelaic Acid", CAT_HIGH_ACID)),
                List.of());

        service.check("u-1", "s-1", "烟酰胺和壬二酸");

        assertEquals(1.0D, meterRegistry.counter(BLOCK_COUNTER,
                "layer", "GUARD_NOTICE", "severity", "CONCERNED").count());
    }
}
