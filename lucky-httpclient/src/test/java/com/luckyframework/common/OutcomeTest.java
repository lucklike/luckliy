package com.luckyframework.common;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 结果包装类测试。
 * <pre>
 * 覆盖以下几条口径约定：
 * 1.失败态恒携带异常对象：fail传入null会被兜底，onFail与getMessage不必判空；
 * 2.getMessage返回异常原始消息，fail(String)不做任何前缀拼接；
 * 3.getResultOrDefault以「值是否为null」而非「是否成功」决定兜底；
 * 4.map/flatMap只传播失败异常，成功但无值时不调用转换函数；
 * 5.toString不解引用结果值，避免敏感信息、超大对象与坏toString进入日志；
 * 6.eq/ne先要求状态命中，再做值比较，失败与未命中的结果恒不相等；
 * 7.absent表达查询未命中，携带零堆栈的共享异常，两个absent结果相等。
 * </pre>
 */
public class OutcomeTest {

    // ------------------------------------------------------------------ 构建

    @Test
    public void okKeepsValueAndCarriesNoThrowable() {
        Outcome<String> outcome = Outcome.ok("body");

        assertTrue(outcome.isSuccess());
        assertFalse(outcome.isFail());
        assertEquals("body", outcome.getResult());
        assertTrue(outcome.nonNull());
        assertNull(outcome.getThrowable());
        assertNull(outcome.getMessage());
    }

    @Test
    public void okWithNullValueIsStillSuccess() {
        Outcome<String> outcome = Outcome.ok(null);

        assertTrue(outcome.isSuccess());
        assertTrue(outcome.isNull());
        assertFalse(outcome.nonNull());
    }

    @Test
    public void voidOkIsSuccessWithNoValue() {
        Outcome<Void> outcome = Outcome.ok();

        assertTrue(outcome.isSuccess());
        assertNull(outcome.getResult());
    }

    @Test
    public void failKeepsOriginalExceptionAndRawMessage() {
        IllegalArgumentException cause = new IllegalArgumentException("bad argument");

        Outcome<String> outcome = Outcome.fail(cause);

        assertTrue(outcome.isFail());
        assertSame(cause, outcome.getThrowable());
        assertEquals("bad argument", outcome.getMessage());
        assertNull(outcome.getResult());
    }

    @Test
    public void failWithStringDoesNotTouchMessageAndKeepsCallSiteStack() {
        Outcome<String> outcome = Outcome.fail("参数为空");

        //不做前缀拼接，取回的即是传入的原文
        assertEquals("参数为空", outcome.getMessage());
        assertTrue(outcome.getThrowable() instanceof IllegalStateException);
        assertEquals("参数为空", outcome.getThrowable().getMessage());
        assertTrue(containsMethod(outcome.getThrowable(), "failWithStringDoesNotTouchMessageAndKeepsCallSiteStack"));
    }

    @Test
    public void failWithNullThrowableStillCarriesAThrowable() {
        Outcome<String> outcome = Outcome.fail((Throwable) null);

        assertTrue(outcome.isFail());
        assertNotNull(outcome.getThrowable());
        assertEquals("Operation failed", outcome.getMessage());
    }

    // ------------------------------------------------------------------ absent / isFound

    @Test
    public void absentIsStacklessSharedFailureResult() {
        Outcome<String> outcome = Outcome.absent();

        //未命中属于失败态，但不携带调用堆栈
        assertTrue(outcome.isFail());
        assertFalse(outcome.isFound());
        assertTrue(outcome.isNotFound());
        assertNull(outcome.getResult());
        assertEquals("No value present", outcome.getMessage());
        assertNotNull(outcome.getThrowable());
        assertSame(Outcome.absent().getThrowable(), outcome.getThrowable());
        assertEquals(0, outcome.getThrowable().getStackTrace().length);
    }

    @Test
    public void absentResultsAreEqualAndHashCodeConsistent() {
        Outcome<String> first = Outcome.absent();
        Outcome<String> second = Outcome.absent();

        //共享同一异常引用，因此两个absent结果相等（fail则按异常引用区分）
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
    }

    @Test
    public void okWithNullValueIsStillFound() {
        Outcome<String> outcome = Outcome.ok(null);

        //命中与有值是两件事：键存在但值为null仍然是found
        assertTrue(outcome.isFound());
        assertFalse(outcome.isNotFound());
        assertTrue(outcome.isNull());
    }

    @Test
    public void failResultIsNotFound() {
        Outcome<String> outcome = Outcome.fail("boom");

        assertFalse(outcome.isFound());
        assertTrue(outcome.isNotFound());
    }

    @Test
    public void absentCauseIsRethrownAsIsByResultOrThrow() {
        Outcome<String> outcome = Outcome.absent();

        RuntimeException thrown = assertThrows(RuntimeException.class, outcome::getResultOrThrow);

        //AbsentCause本身就是RuntimeException，不会被再包装一层
        assertSame(outcome.getThrowable(), thrown);
    }

    // ------------------------------------------------------------------ of / ofVoid

    @Test
    public void ofWrapsSupplierResult() {
        Outcome<Integer> outcome = Outcome.of(() -> 7);

        assertTrue(outcome.isSuccess());
        assertEquals(Integer.valueOf(7), outcome.getResult());
    }

    @Test
    public void ofWrapsThrownException() {
        Outcome<Integer> outcome = Outcome.of(() -> {
            throw new IllegalStateException("broken");
        });

        assertTrue(outcome.isFail());
        assertEquals("broken", outcome.getMessage());
    }

    @Test
    public void ofAlsoCapturesError() {
        Supplier<String> throwing = () -> {
            throw new StackOverflowError("deep");
        };

        Outcome<String> outcome = Outcome.of(throwing);

        //刻意捕获Throwable（含Error），文档已说明该取舍，此处锁定行为不回退
        assertTrue(outcome.isFail());
        assertTrue(outcome.getThrowable() instanceof StackOverflowError);
    }

    @Test
    public void ofVoidWrapsRunnableAndReportsSideEffect() {
        AtomicInteger counter = new AtomicInteger();

        Outcome<Void> outcome = Outcome.ofVoid(() -> counter.incrementAndGet());

        assertTrue(outcome.isSuccess());
        assertEquals(1, counter.get());
    }

    @Test
    public void ofVoidWrapsThrownException() {
        Outcome<Void> outcome = Outcome.ofVoid(() -> {
            throw new IllegalStateException("run failed");
        });

        assertTrue(outcome.isFail());
        assertEquals("run failed", outcome.getMessage());
    }

    // ------------------------------------------------------------------ 取值

    @Test
    public void resultOrDefaultFallsBackWhenValueIsNull() {
        assertEquals("def", Outcome.<String>fail(new IllegalStateException("x")).getResultOrDefault("def"));
        //成功但值就是null时同样兜底：判定依据是值而非状态
        assertEquals("def", Outcome.<String>ok(null).getResultOrDefault("def"));
        assertEquals("v", Outcome.ok("v").getResultOrDefault("def"));
        assertNull(Outcome.<String>ok(null).getResultOrDefault(null));
    }

    @Test
    public void resultOrThrowReturnsValueOnSuccess() {
        assertEquals("v", Outcome.ok("v").getResultOrThrow());
        assertNull(Outcome.<String>ok(null).getResultOrThrow());
    }

    @Test
    public void resultOrThrowRethrowsRuntimeExceptionAsIs() {
        IllegalStateException cause = new IllegalStateException("boom");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> Outcome.<String>fail(cause).getResultOrThrow());

        assertSame(cause, thrown);
    }

    @Test
    public void resultOrThrowRethrowsErrorAsIs() {
        AssertionError cause = new AssertionError("bad state");

        AssertionError thrown = assertThrows(AssertionError.class, () -> Outcome.<String>fail(cause).getResultOrThrow());

        assertSame(cause, thrown);
    }

    @Test
    public void resultOrThrowWrapsCheckedException() {
        Exception cause = new Exception("checked");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> Outcome.<String>fail(cause).getResultOrThrow());

        assertEquals("checked", thrown.getMessage());
        assertSame(cause, thrown.getCause());
    }

    @Test
    public void messageFallsBackToThrowableToStringWhenCauseHasNoMessage() {
        NullPointerException cause = new NullPointerException();

        Outcome<String> outcome = Outcome.fail(cause);

        //异常自身无消息时不能返回null，否则调用方拿不到任何失败原因
        assertNotNull(outcome.getMessage());
        assertTrue(outcome.getMessage().contains(NullPointerException.class.getName()));
    }

    // ------------------------------------------------------------------ eq / ne

    @Test
    public void eqComparesValueOnlyOnSuccess() {
        assertTrue(Outcome.ok("abc").eq("abc"));
        assertFalse(Outcome.ok("abc").eq("abd"));
        //失败结果谈不上相等，即使传入的值与被比值文本相同
        assertFalse(Outcome.<String>fail("abc").eq("abc"));
        //按值相等判定，不要求引用相等
        assertTrue(Outcome.ok(new StringBuilder("abc").toString()).eq("abc"));
    }

    @Test
    public void eqOnNullValueMatchesNullArgument() {
        assertTrue(Outcome.<String>ok(null).eq(null));
        assertFalse(Outcome.<String>ok(null).eq("abc"));
        assertFalse(Outcome.<String>fail("boom").eq(null));
    }

    @Test
    public void neIsJustInverseOfEq() {
        Outcome<Integer> outcome = Outcome.ok(1);

        assertTrue(outcome.ne(2));
        assertFalse(outcome.ne(1));
        //类型不同视为不相等
        assertFalse(outcome.eq("1"));
        assertTrue(outcome.ne("1"));
        //失败结果ne恒为true
        assertTrue(Outcome.<String>fail("boom").ne("anything"));
    }

    @Test
    public void eqTreatsUnhitResultAsNotEqual() {
        //未命中与失败一样谈不上相等，即使传入值与被丢弃的文本相同
        Outcome<String> absent = Outcome.absent();

        assertFalse(absent.eq(null));
        assertFalse(absent.eq("abc"));
        assertTrue(absent.ne(null));
        assertTrue(absent.ne("abc"));
    }

    // ------------------------------------------------------------------ 回调

    @Test
    public void onSuccessOnlyRunsOnSuccessAndReturnsSelf() {
        AtomicBoolean called = new AtomicBoolean();
        Outcome<String> outcome = Outcome.ok("v");

        assertSame(outcome, outcome.onSuccess(value -> called.set(true)));
        assertTrue(called.get());

        AtomicBoolean failCalled = new AtomicBoolean();
        Outcome<String> failed = Outcome.<String>fail("nope");

        assertSame(failed, failed.onSuccess(value -> failCalled.set(true)));
        assertFalse(failCalled.get());
    }

    @Test
    public void onSuccessRunsOnNullValueResult() {
        AtomicBoolean called = new AtomicBoolean();

        Outcome.<String>ok(null).onSuccess(value -> called.set(true));

        //成功回调依据状态而非值，成功但无值时依然触发
        assertTrue(called.get());
    }

    @Test
    public void onNonNullOnlyRunsWhenValuePresent() {
        AtomicBoolean called = new AtomicBoolean();
        Outcome<String> outcome = Outcome.ok("v");

        assertSame(outcome, outcome.onNonNull(value -> called.set(true)));
        assertTrue(called.get());

        AtomicBoolean nullCalled = new AtomicBoolean();
        Outcome.<String>ok(null).onNonNull(value -> nullCalled.set(true));
        assertFalse(nullCalled.get());
    }

    @Test
    public void onFailNeverReceivesNullThrowable() {
        AtomicBoolean called = new AtomicBoolean();
        Outcome<String> outcome = Outcome.<String>fail((Throwable) null).onFail(cause -> {
            assertNotNull(cause);
            called.set(true);
        });

        assertTrue(called.get());

        AtomicBoolean successCalled = new AtomicBoolean();
        Outcome.ok("v").onFail(cause -> successCalled.set(true));
        assertFalse(successCalled.get());
    }

    // ------------------------------------------------------------------ map / flatMap

    @Test
    public void mapConvertsPresentValue() {
        Outcome<Integer> outcome = Outcome.ok("abc").map(String::length);

        assertTrue(outcome.isSuccess());
        assertEquals(Integer.valueOf(3), outcome.getResult());
    }

    @Test
    public void mapSkipsNullValue() {
        AtomicBoolean called = new AtomicBoolean();

        Outcome<Integer> outcome = Outcome.<String>ok(null).map(value -> {
            called.set(true);
            return value.length();
        });

        assertFalse(called.get());
        assertTrue(outcome.isSuccess());
        assertNull(outcome.getResult());
    }

    @Test
    public void mapPropagatesFailureCause() {
        IllegalStateException cause = new IllegalStateException("down");

        Outcome<Integer> outcome = Outcome.<String>fail(cause).map(String::length);

        assertTrue(outcome.isFail());
        assertSame(cause, outcome.getThrowable());
    }

    @Test
    public void flatMapChainsNextOutcome() {
        Outcome<Integer> outcome = Outcome.ok("abc").flatMap(value -> Outcome.of(() -> {
            throw new IllegalStateException("len=" + value.length());
        }));

        assertTrue(outcome.isFail());
        assertEquals("len=3", outcome.getMessage());
    }

    @Test
    public void flatMapSkipsNullValueAndPropagatesFailure() {
        AtomicBoolean called = new AtomicBoolean();

        Outcome<Integer> nullValue = Outcome.<String>ok(null).flatMap(value -> {
            called.set(true);
            return Outcome.ok(value.length());
        });
        assertFalse(called.get());
        assertTrue(nullValue.isSuccess());

        IllegalStateException cause = new IllegalStateException("down");
        Outcome<Integer> failed = Outcome.<String>fail(cause).flatMap(value -> Outcome.ok(value.length()));
        assertSame(cause, failed.getThrowable());
    }

    @Test
    public void flatMapRejectsNullOutcome() {
        assertThrows(NullPointerException.class, () -> Outcome.ok("abc").map(value -> value).flatMap(value -> null));
    }

    // ------------------------------------------------------------------ equals / hashCode / toString

    @Test
    public void valueEqualityIsBasedOnStateAndResult() {
        assertEquals(Outcome.ok("v"), Outcome.ok("v"));
        assertEquals(Outcome.ok("v").hashCode(), Outcome.ok("v").hashCode());
        assertNotEquals(Outcome.ok("v"), Outcome.ok("w"));
        assertNotEquals(Outcome.ok("v"), Outcome.<String>fail("v"));
        assertNotEquals(Outcome.ok("v"), "v");
        assertEquals(Outcome.ok(null), Outcome.ok(null));
    }

    @Test
    public void failureEqualityIsBasedOnThrowableIdentity() {
        //Throwable未重写equals，异常按引用比较
        IllegalStateException cause = new IllegalStateException("same");

        assertEquals(Outcome.fail(cause), Outcome.fail(cause));
        assertEquals(Outcome.fail(cause).hashCode(), Outcome.fail(cause).hashCode());
        assertNotEquals(Outcome.<String>fail(cause), Outcome.<String>fail(new IllegalStateException("same")));
    }

    @Test
    public void toStringNeverTouchesResultValue() {
        Outcome<BrokenToString> outcome = Outcome.ok(new BrokenToString());

        String text = outcome.toString();

        assertTrue(text.contains(BrokenToString.class.getName()));
        assertFalse(text.contains("secret"));
        assertTrue(text.contains("success=true"));
    }

    @Test
    public void toStringAbbreviatesLongCauseAndMentionsFailure() {
        StringBuilder longMessage = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            longMessage.append('x');
        }

        String text = Outcome.<String>fail(longMessage.toString()).toString();

        assertTrue(text.contains("success=false"));
        assertFalse(text.contains(longMessage.toString()));
        assertTrue(text.length() < 300);
    }

    private static boolean containsMethod(Throwable throwable, String methodName) {
        for (StackTraceElement element : throwable.getStackTrace()) {
            if (methodName.equals(element.getMethodName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * toString会抛异常且包含敏感字样的结果值
     */
    private static class BrokenToString {

        @Override
        public String toString() {
            throw new IllegalStateException("secret must not be logged");
        }
    }
}
