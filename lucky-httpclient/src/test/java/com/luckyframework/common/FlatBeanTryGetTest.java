package com.luckyframework.common;

import com.luckyframework.conversion.TypeConversionException;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 按键取值链（{@link ObjectUtils#tryGet(Object, String)}与{@link FlatBean}的tryGet族）
 * 由TryValue迁移到{@link Outcome}之后的口径测试。
 * <pre>
 * 1.命中用isFound()表达，键存在但值为null同样是命中，与未命中可区分（保留原TryValue的三态语义）；
 * 2.未命中不再丢弃异常，取不到Key的GetValueException（及其cause）通过失败态带回给调用方；
 * 3.FlatBean.tryGet(key,Type)转换失败时收进失败态，不再让异常穿透名为tryGet的方法；
 * 4.未命中时不做类型转换，失败原因保持为「取不到Key」而不是「转换失败」；
 * 5.'?'安全表达式落空时返回的是ok(null)，而不是失败态（沿用get的既有语义）；
 * 6.ObjectUtils.set沿Key链建节点的内部探测走零堆栈的absent，不影响对外结果。
 * </pre>
 */
public class FlatBeanTryGetTest {

    private static FlatBean<Map<String, Object>> beanOf(Object... kvPairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kvPairs.length; i += 2) {
            map.put((String) kvPairs[i], kvPairs[i + 1]);
        }
        return FlatBean.of(map);
    }

    // ------------------------------------------------------------------ 命中与三态

    @Test
    public void hitOnMapIsFoundAndCarriesTheValue() {
        FlatBean<Map<String, Object>> flatBean = beanOf("name", "tom");

        Outcome<?> outcome = flatBean.tryGet("name");

        assertTrue(outcome.isFound());
        assertFalse(outcome.isNotFound());
        assertEquals("tom", outcome.getResult());
    }

    @Test
    public void keyPresentWithNullValueIsStillFound() {
        FlatBean<Map<String, Object>> flatBean = beanOf("nullKey", null);

        Outcome<?> outcome = flatBean.tryGet("nullKey");

        //三态中「键存在但值为null」这一档必须能与「键不存在」区分开
        assertTrue(outcome.isFound());
        assertTrue(outcome.isNull());
        assertNull(outcome.getResult());
    }

    @Test
    public void missKeepsTheGetValueExceptionAsTheFailureReason() {
        FlatBean<Map<String, Object>> flatBean = beanOf("name", "tom");

        Outcome<?> outcome = flatBean.tryGet("noSuchKey");

        assertTrue(outcome.isNotFound());
        assertTrue(outcome.getThrowable() instanceof ObjectUtils.GetValueException);
        assertTrue(outcome.getMessage().contains("noSuchKey"));
        //迁移后不再丢弃底层原因，cause仍指向具体哪一段Key取不到
        assertTrue(outcome.getThrowable().getCause() instanceof ObjectUtils.FieldNotExistException);
        assertTrue(outcome.getThrowable().getStackTrace().length > 0);
    }

    // ------------------------------------------------------------------ 带类型的tryGet

    @Test
    public void typedTryGetConvertsTheValue() {
        FlatBean<Map<String, Object>> flatBean = beanOf("age", "18");

        Outcome<Integer> outcome = flatBean.tryGet("age", Integer.class);
        Outcome<Integer> intOutcome = flatBean.tryGetInt("age");

        assertTrue(outcome.isFound());
        assertEquals(Integer.valueOf(18), outcome.getResult());
        assertEquals(Integer.valueOf(18), intOutcome.getResult());
    }

    @Test
    public void typedTryGetOnMissKeepsTheGetFailureReason() {
        FlatBean<Map<String, Object>> flatBean = beanOf("name", "tom");

        Outcome<Integer> outcome = flatBean.tryGet("noSuchKey", Integer.class);

        //未命中时不参与转换，失败原因仍是取不到Key
        assertTrue(outcome.isNotFound());
        assertTrue(outcome.getThrowable() instanceof ObjectUtils.GetValueException);
    }

    @Test
    public void conversionFailureBecomesFailStateInsteadOfThrowing() {
        FlatBean<Map<String, Object>> flatBean = beanOf("age", "not-a-number");

        //迁移前这里会抛出TypeConversionException，穿过名为tryGet的方法
        Outcome<Integer> outcome = flatBean.tryGet("age", Integer.class);

        assertTrue(outcome.isFail());
        assertFalse(outcome.isFound());
        assertTrue(outcome.getThrowable() instanceof TypeConversionException);
        assertNotNull(outcome.getMessage());
        assertNull(outcome.getResult());
    }

    @Test
    public void tryGetListConvertsEachElement() {
        FlatBean<Map<String, Object>> flatBean = beanOf("nums", Arrays.asList("1", "2"));

        Outcome<List<Integer>> outcome = flatBean.tryGetList("nums", Integer.class);

        assertTrue(outcome.isFound());
        assertEquals(Arrays.asList(1, 2), outcome.getResult());
    }

    // ------------------------------------------------------------------ 嵌套Key与表达式

    @Test
    public void nestedKeyPathHitsLeafAndReportsMissingLeaf() {
        FlatBean<Map<String, Object>> flatBean = beanOf();

        flatBean.set("a.b.c", 5);

        assertEquals(Integer.valueOf(5), flatBean.tryGet("a.b.c").getResult());
        //中间节点存在，叶子不存在，属于未命中
        assertTrue(flatBean.tryGet("a.b.x").isNotFound());
        assertTrue(flatBean.tryGet("a").isFound());
    }

    @Test
    public void setBuildsIntermediateNodesThroughStacklessAbsentProbe() {
        FlatBean<Map<String, Object>> flatBean = beanOf();

        //set的Key链探测逐段落空属于正常控制流，不应留下堆栈
        flatBean.set("x.y.z", "deep");

        assertEquals("deep", flatBean.tryGet("x.y.z").getResult());
        assertTrue(flatBean.tryGet("x.y").isFound());
    }

    @Test
    public void safeExpressionReportsNullAsFound() {
        FlatBean<Map<String, Object>> flatBean = beanOf("name", "tom");

        //带'?'的安全表达式落空时get直接返回null，因此tryGet是命中且值为null，而非失败
        Outcome<?> outcome = flatBean.tryGet("noSuch?.deep");

        assertTrue(outcome.isFound());
        assertTrue(outcome.isNull());
        //不加'?'时同样表达式则是未命中
        assertTrue(flatBean.tryGet("noSuch.deep").isNotFound());
    }

    // ------------------------------------------------------------------ ObjectUtils对外API

    @Test
    public void objectUtilsTryGetReadsPojoGetter() {
        User user = new User();
        user.setName("tom");

        Outcome<?> hit = ObjectUtils.tryGet(user, "name");
        Outcome<?> miss = ObjectUtils.tryGet(user, "noSuchProperty");

        assertTrue(hit.isFound());
        assertEquals("tom", hit.getResult());
        assertTrue(miss.isNotFound());
        assertTrue(miss.getThrowable() instanceof ObjectUtils.GetValueException);
    }

    @Test
    public void objectUtilsTryGetOnPojoWithNullPropertyIsFound() {
        Outcome<?> outcome = ObjectUtils.tryGet(new User(), "name");

        assertTrue(outcome.isFound());
        assertTrue(outcome.isNull());
    }

    @Test
    public void removeReliesOnFoundStateAndDeletesTheEntry() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", "tom");

        assertEquals("tom", ObjectUtils.remove(map, "name"));
        assertFalse(map.containsKey("name"));
        //未命中的key直接返回null，不抛异常
        assertNull(ObjectUtils.remove(map, "noSuchKey"));
    }

    @Test
    public void eqStillComparesTheExtractedValue() {
        FlatBean<Map<String, Object>> flatBean = beanOf("name", "tom", "nullKey", null);

        assertTrue(flatBean.tryGet("name").eq("tom"));
        assertFalse(flatBean.tryGet("name").eq(null));
        //值为null的键命中，但eq(null)按值比较同样成立
        assertTrue(flatBean.tryGet("nullKey").eq(null));
        //未命中谈不上相等
        assertFalse(flatBean.tryGet("noSuchKey").eq("tom"));
        assertTrue(flatBean.tryGet("noSuchKey").ne("tom"));
    }

    public static class User {

        private String name;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }
}
