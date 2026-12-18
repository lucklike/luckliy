package com.luckyframework.common;

import com.luckyframework.conversion.ConversionUtils;
import com.luckyframework.serializable.SerializationTypeToken;
import org.springframework.core.ResolvableType;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Properties;

/**
 * 支持扁平化操作的 Bean 对象
 *
 * @author fukang
 * @version 1.0.0
 * @date 2025/11/27 01:18
 */
public class FlatBean<T> implements ExpressionBean<T> {
    // 空实例
    public static final FlatBean<?> NULL = new FlatBean<>(null);

    private final T bean;

    private FlatBean(T bean) {
        this.bean = bean;
    }

    public static <T> FlatBean<T> of(T bean) {
        return new FlatBean<>(bean);
    }

    public static FlatBean<?> mapBean() {
        return of(new LinkedHashMap<>());
    }

    public static FlatBean<?> listBean() {
        return of(new ArrayList<>());
    }

    public static FlatBean<?> forProperties(Properties properties) {
        Enumeration<?> enumeration = properties.propertyNames();
        FlatBean<?> flatBean = null;
        while (enumeration.hasMoreElements()) {
            String key = (String) enumeration.nextElement();
            if (flatBean == null) {
                if (ObjectUtils.firstIsArrayKey(key)) {
                    flatBean = FlatBean.of(new ArrayList<>());
                } else {
                    flatBean = FlatBean.of(new LinkedHashMap<>());
                }
            }
            flatBean.set(key, properties.getProperty(key));
        }
        return flatBean == null ? FlatBean.NULL : flatBean;
    }

    @Override
    public T getBean() {
        return bean;
    }

    @Override
    public void set(String key, Object value) {
        ObjectUtils.set(bean, key, value);
    }

    //------------------------------------------------------------------------
    //                              to
    //------------------------------------------------------------------------

    @Override
    public <R> FlatBean<R> to(Type type) {
        return FlatBean.of(beanConvert(type));
    }

    @Override
    public <R> FlatBean<R> to(Class<R> type) {
        return to((Type) type);
    }

    @Override
    public <R> FlatBean<R> to(SerializationTypeToken<R> typeToken) {
        return to(typeToken.getType());
    }

    @Override
    public <R> FlatBean<R> to(ResolvableType type) {
        return to(type.getType());
    }

    //------------------------------------------------------------------------
    //                              get
    //------------------------------------------------------------------------

    @Override
    public <V> V get(String key, Type type) {
        return ConversionUtils.conversion(ObjectUtils.get(bean, key), type);
    }

    //------------------------------------------------------------------------
    //                             Get FlatBean
    //------------------------------------------------------------------------

    public FlatBean<?> getFlatBean(String key) {
        return FlatBean.of(ObjectUtils.get(bean, key));
    }

    public <V> FlatBean<V> getFlatBean(String key, Type type) {
        return FlatBean.of(get(key, type));
    }

    public <V> FlatBean<V> getFlatBean(String key, ResolvableType type) {
        return getFlatBean(key, type.getType());
    }

    public <V> FlatBean<V> getFlatBean(String key, SerializationTypeToken<V> typeToken) {
        return getFlatBean(key, typeToken.getType());
    }

    public <V> FlatBean<V> getFlatBean(String key, Class<V> clazz) {
        return getFlatBean(key, (Type) clazz);
    }


    //------------------------------------------------------------------------
    //                            Try Get
    //------------------------------------------------------------------------

    public Outcome<?> tryGet(String key) {
        return ObjectUtils.tryGet(bean, key);
    }

    public <V> Outcome<V> tryGet(String key, Type type) {
        Outcome<?> outcome = tryGet(key);
        //未命中时原样传播原因，不再做转换
        if (outcome.isNotFound()) {
            return Outcome.fail(outcome.getThrowable());
        }
        //转换失败同样收进失败态，保证tryGet名实相符不再向外抛异常
        return Outcome.of(() -> ConversionUtils.<V>conversion(outcome.getResult(), type));
    }

    public <V> Outcome<V> tryGet(String key, ResolvableType type) {
        return tryGet(key, type.getType());
    }

    public <V> Outcome<V> tryGet(String key, SerializationTypeToken<V> typeToken) {
        return tryGet(key, typeToken.getType());
    }

    public <V> Outcome<V> tryGet(String key, Class<V> clazz) {
        return tryGet(key, (Type) clazz);
    }

    public <E> Outcome<List<E>> tryGetList(String key, Class<E> elementClass) {
        return tryGet(key, ResolvableType.forClassWithGenerics(List.class, elementClass));
    }

    public Outcome<List<Object>> tryGetList(String key) {
        return tryGetList(key, Object.class);
    }

    //------------------------------------------------------------------------
    //                       Basic Types Try Get
    //------------------------------------------------------------------------

    public Outcome<String> tryGetString(String key) {
        return tryGet(key, String.class);
    }

    public Outcome<Integer> tryGetInt(String key) {
        return tryGet(key, Integer.class);
    }

    public Outcome<Long> tryGetLong(String key) {
        return tryGet(key, Long.class);
    }

    public Outcome<Double> tryGetDouble(String key) {
        return tryGet(key, Double.class);
    }

    public Outcome<Boolean> tryGetBoolean(String key) {
        return tryGet(key, Boolean.class);
    }

    public Outcome<Float> tryGetFloat(String key) {
        return tryGet(key, Float.class);
    }

    public Outcome<Short> tryGetShort(String key) {
        return tryGet(key, Short.class);
    }

    public Outcome<Byte> tryGetByte(String key) {
        return tryGet(key, Byte.class);
    }

    public Outcome<Character> tryGetChar(String key) {
        return tryGet(key, Character.class);
    }

    //------------------------------------------------------------------------
    //                      Basic Types Array Try Get
    //------------------------------------------------------------------------

    public Outcome<String[]> tryGetStringArray(String key) {
        return tryGet(key, String[].class);
    }

    public Outcome<Integer[]> tryGetIntArray(String key) {
        return tryGet(key, Integer[].class);
    }

    public Outcome<Long[]> tryGetLongArray(String key) {
        return tryGet(key, Long[].class);
    }

    public Outcome<Double[]> tryGetDoubleArray(String key) {
        return tryGet(key, Double[].class);
    }

    public Outcome<Boolean[]> tryGetBooleanArray(String key) {
        return tryGet(key, Boolean[].class);
    }

    public Outcome<Float[]> tryGetFloatArray(String key) {
        return tryGet(key, Float[].class);
    }

    public Outcome<Short[]> tryGetShortArray(String key) {
        return tryGet(key, Short[].class);
    }

    public Outcome<Byte[]> tryGetByteArray(String key) {
        return tryGet(key, Byte[].class);
    }

    public Outcome<Character[]> tryGetCharArray(String key) {
        return tryGet(key, Character[].class);
    }

    //------------------------------------------------------------------------
    //                      Basic Types Array Try Get
    //------------------------------------------------------------------------

    public Outcome<List<String>> tryGetStringList(String key) {
        return tryGetList(key, String.class);
    }

    public Outcome<List<Integer>> tryGetIntList(String key) {
        return tryGetList(key, Integer.class);
    }

    public Outcome<List<Long>> tryGetLongList(String key) {
        return tryGetList(key, Long.class);
    }

    public Outcome<List<Double>> tryGetDoubleList(String key) {
        return tryGetList(key, Double.class);
    }

    public Outcome<List<Boolean>> tryGetBooleanList(String key) {
        return tryGetList(key, Boolean.class);
    }

    public Outcome<List<Float>> tryGetFloatList(String key) {
        return tryGetList(key, Float.class);
    }

    public Outcome<List<Short>> tryGetShortList(String key) {
        return tryGetList(key, Short.class);
    }

    public Outcome<List<Byte>> tryGetByteList(String key) {
        return tryGetList(key, Byte.class);
    }

    public Outcome<List<Character>> tryGetCharList(String key) {
        return tryGetList(key, Character.class);
    }

    @Override
    public String toString() {
        return "@FlatBean: " + bean;
    }
}
