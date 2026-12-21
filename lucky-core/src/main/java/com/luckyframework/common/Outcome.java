package com.luckyframework.common;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 结果
 * <p>
 * 用于封装一次可能失败的操作结果：成功时携带业务结果值，失败时携带异常信息，
 * 调用方通过 {@link #isSuccess()} 判断结果状态，无需感知异常即可拿到失败原因。
 * <p>
 * 实例为不可变对象：全部字段为final且对外只读，可安全地在多线程之间传递与共享。
 *
 * @author fukang
 * @version 1.0.0
 * @date 2026-11-03
 */
public final class Outcome<T> {

    /**
     * 失败但未提供任何异常（或消息）时使用的兜底描述
     */
    private static final String UNKNOWN_CAUSE_MESSAGE = "Operation failed";

    /**
     * 「不存在」结果的描述
     */
    private static final String ABSENT_MESSAGE = "No value present";

    /**
     * 「不存在」结果携带的共享异常：不携带堆栈，可在未命中高频路径上重复复用
     */
    private static final Throwable ABSENT_CAUSE = new AbsentCause(ABSENT_MESSAGE);

    /**
     * toString中异常描述的最大长度，避免超长异常链刷爆日志
     */
    private static final int TO_STRING_MAX_CAUSE_LENGTH = 200;

    private final boolean success;
    private final T result;
    private final Throwable throwable;

    private Outcome(boolean success, T result, Throwable throwable) {
        this.success = success;
        this.result = result;
        if (success) {
            this.throwable = null;
        } else {
            //不变式：失败态一定携带一个异常对象，调用方传入null时在此兜底，
            //使onFail回调与getMessage永远不必判空
            this.throwable = throwable != null ? throwable : new IllegalStateException(UNKNOWN_CAUSE_MESSAGE);
        }
    }

    /**
     * 构建成功结果
     *
     * @param result 业务结果值，允许为null
     */
    public static <T> Outcome<T> ok(T result) {
        return new Outcome<T>(true, result, null);
    }

    /**
     * 构建成功结果（结果为void场景）
     */
    public static Outcome<Void> ok() {
        return new Outcome<>(true, null, null);
    }

    /**
     * 构建失败结果
     * <p>
     * throwable为null时会被兜底为一个描述为"Operation failed"的{@link IllegalStateException}，
     * 因此失败结果总是可用于定位原因。
     *
     * @param throwable 导致失败的异常
     */
    public static <T> Outcome<T> fail(Throwable throwable) {
        return new Outcome<>(false, null, throwable);
    }

    /**
     * 构建失败结果（仅失败消息，无异常对象）
     * <p>
     * 消息<b>原样保留</b>，{@link #getMessage()}返回的就是这里传入的message，不做任何前缀拼接；
     * 占位异常在本方法调用点生成，其堆栈可用于定位失败来源。
     *
     * @param message 失败消息
     */
    public static <T> Outcome<T> fail(String message) {
        return new Outcome<>(false, null, new IllegalStateException(message));
    }

    /**
     * 构建「不存在」的失败结果
     * <p>
     * 用于表达<b>查询未命中</b>（如按key取值时key不存在）这类正常控制流，而不是操作出错。
     * 它与其他失败结果同样可以{@link #getThrowable()}取到异常，但该异常是<b>所有absent结果
     * 共享的单例且不携带堆栈</b>，因此不会在未命中高频路径上产生fillInStackTrace开销；
     * 代价是不指望它指向某个调用点，也不得对它调用setStackTrace/initCause。
     * 两个{@code absent()}结果是相等的（{@link #equals(Object)}按异常引用比较）。
     */
    public static <T> Outcome<T> absent() {
        return new Outcome<>(false, null, ABSENT_CAUSE);
    }

    /**
     * 执行一个可能抛异常的操作并封装为结果对象
     * <p>
     * 这里刻意捕获<b>Throwable</b>而不仅是Exception——本类的定位是「让调用方不必感知异常」，
     * 代价是<b>Error（如OutOfMemoryError、StackOverflowError）同样会被吞掉并转为失败结果</b>；
     * 需要让JVM错误照常终止线程的场景请勿使用本方法。
     *
     * @param supplier 结果提供者
     */
    public static <T> Outcome<T> of(Supplier<T> supplier) {
        try {
            return ok(supplier.get());
        } catch (Throwable e) {
            return fail(e);
        }
    }

    /**
     * 执行一个无返回值且可能抛异常的操作并封装为结果对象
     * <p>
     * 独立命名而不与{@link #of(Supplier)}构成重载，是为了避免
     * {@code Outcome.of(() -> sb.append('a'))}这类「方法调用形式」的lambda
     * 同时兼容Runnable与Supplier而产生的重载歧义编译错误。
     * 异常吞掉{@code Throwable}的取舍同{@link #of(Supplier)}。
     *
     * @param action 无返回值的操作
     */
    public static Outcome<Void> ofVoid(Runnable action) {
        try {
            action.run();
            return ok();
        } catch (Throwable e) {
            return fail(e);
        }
    }

    /**
     * 是否成功
     */
    public boolean isSuccess() {
        return success;
    }

    /**
     * 是否失败
     */
    public boolean isFail() {
        return !success;
    }

    /**
     * 值为null?（失败结果的值恒为null，因此失败结果这里也为true）
     */
    public boolean isNull() {
        return result == null;
    }

    /**
     * 值不为null?
     */
    public boolean nonNull() {
        return !isNull();
    }

    /**
     * 查询命中？（键存在、或操作成功）
     * <p>
     * 与{@link #isSuccess()}同义，专为「按键取值」这类查询语义的调用点准备：
     * {@code ok(v)}与{@code ok(null)}都算命中（键存在但值为null），
     * {@link #fail(Throwable)}与{@link #absent()}都是未命中。
     * 注意判定依据是状态而非值，要确认「有值」请用{@link #nonNull()}。
     */
    public boolean isFound() {
        return success;
    }

    /**
     * 查询未命中？是{@link #isFound()}的取反
     */
    public boolean isNotFound() {
        return !success;
    }

    /**
     * 成功且结果值等于指定值
     * <p>
     * 先要求状态成立（命中），再做值比较，因此<b>失败结果恒为false</b>；
     * 成功但结果值为null时，与传入的null比较返回true。
     *
     * @param obj 待比较的值
     */
    public boolean eq(Object obj) {
        return success && Objects.equals(result, obj);
    }

    /**
     * 结果值不等于指定值，是{@link #eq(Object)}取反
     * <p>
     * 失败结果既谈不上相等，因此<b>恒为true</b>。
     *
     * @param obj 待比较的值
     */
    public boolean ne(Object obj) {
        return !eq(obj);
    }

    /**
     * 获取业务结果值，失败时返回null,同{@link #getResult()}
     */
    public T getValue() {
        return getResult();
    }

    /**
     * 获取业务结果值，结果值为null时返回默认值,同{@link #getResultOrDefault(Object)}
     * <p>
     * 判定依据是<b>值本身是否为null</b>而非操作是否成功：失败、以及成功但无值，都会返回defaultValue。
     * 需要区分「成功但值就是null」与「失败」时，请改用{@link #isSuccess()}自行判断。
     *
     * @param defaultValue 结果值为null时的默认值
     */
    public T getValueOrDefault(T defaultValue) {
        return getResultOrDefault(defaultValue);

    }

    /**
     * 获取业务结果值，结果值为null时返回默认值,同{@link #getValueOrCalculate(Supplier)}
     * <p>
     * 判定依据是<b>值本身是否为null</b>而非操作是否成功：失败、以及成功但无值，都会返回defaultValue。
     * 需要区分「成功但值就是null」与「失败」时，请改用{@link #isSuccess()}自行判断。
     *
     * @param calculateSupplier 结果值为null时的默认值
     */
    public T getValueOrCalculate(Supplier<T> calculateSupplier) {
        return getResultOrCalculate(calculateSupplier);
    }

    /**
     * 获取业务结果值，失败时返回null
     */
    public T getResult() {
        return result;
    }

    /**
     * 获取业务结果值，结果值为null时返回默认值
     * <p>
     * 判定依据是<b>值本身是否为null</b>而非操作是否成功：失败、以及成功但无值，都会返回defaultValue。
     * 需要区分「成功但值就是null」与「失败」时，请改用{@link #isSuccess()}自行判断。
     *
     * @param defaultValue 结果值为null时的默认值
     */
    public T getResultOrDefault(T defaultValue) {
        return result != null ? result : defaultValue;
    }


    /**
     * 获取业务结果值，结果值为null时返回默认值
     * <p>
     * 判定依据是<b>值本身是否为null</b>而非操作是否成功：失败、以及成功但无值，都会返回defaultValue。
     * 需要区分「成功但值就是null」与「失败」时，请改用{@link #isSuccess()}自行判断。
     *
     * @param calculateSupplier 结果值为null时的默认值
     */
    public T getResultOrCalculate(Supplier<T> calculateSupplier) {
        return result != null ? result : calculateSupplier.get();
    }

    /**
     * 获取业务结果值，失败时抛出异常
     * <p>
     * 导致失败的异常为{@link RuntimeException}或{@link Error}时<b>原样抛出</b>，
     * 其余（受检异常）包装为{@link IllegalStateException}抛出；
     * 操作成功但结果为null时不抛异常，直接返回null。
     */
    public T getResultOrThrow() {
        if (!success) {
            if (throwable instanceof RuntimeException) {
                throw (RuntimeException) throwable;
            }
            if (throwable instanceof Error) {
                throw (Error) throwable;
            }
            throw new IllegalStateException(throwable.getMessage(), throwable);
        }
        return result;
    }

    /**
     * 获取导致失败的异常，成功时返回null，失败时保证非null
     */
    public Throwable getThrowable() {
        return throwable;
    }

    /**
     * 获取失败原因消息，成功时返回null
     * <p>
     * 返回导致失败的异常的<b>原始消息</b>；当异常自身没有消息时回退为异常的toString，
     * 以保证失败态总能拿到一段可读的原因描述。
     */
    public String getMessage() {
        if (throwable == null) {
            return null;
        }
        String message = throwable.getMessage();
        return message != null ? message : throwable.toString();
    }

    /**
     * 成功时执行action
     *
     * @param action 成功回调，入参为业务结果值（可能为null）
     */
    public Outcome<T> onSuccess(Consumer<T> action) {
        if (success) {
            action.accept(result);
        }
        return this;
    }

    /**
     * 值不为null时执行action
     *
     * @param action 回调，入参为业务结果值
     */
    public Outcome<T> onNonNull(Consumer<T> action) {
        if (nonNull()) {
            action.accept(result);
        }
        return this;
    }

    /**
     * 失败时执行action
     *
     * @param action 失败回调，入参为导致失败的异常（保证非null）
     */
    public Outcome<T> onFail(Consumer<Throwable> action) {
        if (!success) {
            action.accept(throwable);
        }
        return this;
    }

    /**
     * 成功且有值时对结果值做转换
     * <p>
     * 失败时原样传播同一个异常；成功但值为null时不调用mapper，返回值为null的成功结果。
     *
     * @param mapper 转换函数
     * @return 转换后的结果
     */
    public <R> Outcome<R> map(Function<? super T, ? extends R> mapper) {
        if (!success) {
            return new Outcome<R>(false, null, throwable);
        }
        if (result == null) {
            return ok(null);
        }
        return ok(mapper.apply(result));
    }

    /**
     * 成功且有值时把结果值转换为另一个结果对象
     * <p>
     * 失败时原样传播同一个异常；成功但值为null时不调用mapper，返回值为null的成功结果。
     *
     * @param mapper 转换函数，返回值不可为null
     * @return mapper产生的结果
     */
    public <R> Outcome<R> flatMap(Function<? super T, ? extends Outcome<R>> mapper) {
        if (!success) {
            return new Outcome<R>(false, null, throwable);
        }
        if (result == null) {
            return ok(null);
        }
        Outcome<R> mapped = mapper.apply(result);
        if (mapped == null) {
            throw new NullPointerException("The Outcome produced by flatMap mapper must not be null");
        }
        return mapped;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Outcome)) {
            return false;
        }
        Outcome<?> other = (Outcome<?>) o;
        //Throwable未重写equals，异常按引用比较
        return success == other.success
                && Objects.equals(result, other.result)
                && Objects.equals(throwable, other.throwable);
    }

    @Override
    public int hashCode() {
        int hash = success ? 1 : 0;
        hash = 31 * hash + (result == null ? 0 : result.hashCode());
        hash = 31 * hash + (throwable == null ? 0 : throwable.hashCode());
        return hash;
    }

    /**
     * 结果摘要
     * <p>
     * 有意<b>不调用</b>业务结果值的toString：结果值常是整个响应体，可能极大或含有敏感信息，
     * 且用户类的toString本身也可能抛异常。这里只输出结果值的类型名，异常描述则截断长度。
     */
    @Override
    public String toString() {
        return "Outcome{"
                + "success=" + success
                + ", result=" + (result == null ? "null" : "(" + result.getClass().getName() + ")")
                + ", throwable=" + (throwable == null ? "null" : abbreviate(throwable.toString()))
                + '}';
    }

    private static String abbreviate(String text) {
        if (text.length() <= TO_STRING_MAX_CAUSE_LENGTH) {
            return text;
        }
        return text.substring(0, TO_STRING_MAX_CAUSE_LENGTH) + "...";
    }

    /**
     * 「不存在」占位异常，屏蔽掉堆栈填充
     */
    private static final class AbsentCause extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private AbsentCause(String message) {
            super(message);
        }

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }
}
