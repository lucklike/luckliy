package com.luckyframework.debug;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 泛型方法的参数类型解析。
 *
 * 继承方法声明在父接口中时，Method#getGenericParameterTypes() 返回的是
 * 父接口的类型变量（例如 BaseDBApi&lt;E&gt; 的 E）。直接按 Object 绑定会把
 * JSON 参数转成 LinkedHashMap，Java 代码也无法按实际实体类型校验。
 * 这里沿组件类的泛型继承链建立类型变量映射（BaseDBApi&lt;User&gt; → User），
 * 与插件侧展示的类型保持一致。
 */
final class DebugGenericTypes {

    private DebugGenericTypes() {
    }

    /**
     * 方法参数在 [apiClass] 视角下的实际泛型类型。
     *
     * 无法解析的类型变量保持原样，由调用方按擦除后的边界处理；
     * 这与直接使用 Method#getGenericParameterTypes() 的旧行为一致。
     */
    static Type[] parameterTypesOf(Method method, Class<?> apiClass) {
        Type[] declared = method.getGenericParameterTypes();
        Map<TypeVariable<?>, Type> bindings = new HashMap<TypeVariable<?>, Type>();
        collectType(apiClass, bindings);
        Type[] resolved = new Type[declared.length];
        for (int i = 0; i < declared.length; i++) {
            resolved[i] = resolve(declared[i], bindings, new HashSet<TypeVariable<?>>());
        }
        return resolved;
    }

    /** 收集一个类型（类、参数化类型或类型变量）沿祖先链的泛型实参映射。 */
    private static void collectType(Type type, Map<TypeVariable<?>, Type> bindings) {
        if (type instanceof ParameterizedType) {
            ParameterizedType parameterized = (ParameterizedType) type;
            Type raw = parameterized.getRawType();
            if (!(raw instanceof Class)) {
                return;
            }
            Class<?> rawClass = (Class<?>) raw;
            TypeVariable<?>[] variables = rawClass.getTypeParameters();
            Type[] arguments = parameterized.getActualTypeArguments();
            int count = Math.min(variables.length, arguments.length);
            for (int i = 0; i < count; i++) {
                // 实参本身也可能是父接口的类型变量，先按已收集的映射展开
                Type argument = resolve(arguments[i], bindings, new HashSet<TypeVariable<?>>());
                bindings.put(variables[i], argument);
            }
            collectClass(rawClass, bindings);
        } else if (type instanceof Class) {
            collectClass((Class<?>) type, bindings);
        }
    }

    private static void collectClass(Class<?> clazz, Map<TypeVariable<?>, Type> bindings) {
        Type superclass = clazz.getGenericSuperclass();
        if (superclass != null) {
            collectType(superclass, bindings);
        }
        Type[] interfaces = clazz.getGenericInterfaces();
        for (Type type : interfaces) {
            collectType(type, bindings);
        }
    }

    /** 递归展开类型里的类型变量；[visiting] 阻断自引用的类型变量链。 */
    private static Type resolve(
            Type type,
            Map<TypeVariable<?>, Type> bindings,
            Set<TypeVariable<?>> visiting
    ) {
        if (type instanceof TypeVariable) {
            TypeVariable<?> variable = (TypeVariable<?>) type;
            Type bound = bindings.get(variable);
            if (bound == null || bound == variable || !visiting.add(variable)) {
                return type;
            }
            try {
                return resolve(bound, bindings, visiting);
            } finally {
                visiting.remove(variable);
            }
        }
        if (type instanceof ParameterizedType) {
            ParameterizedType parameterized = (ParameterizedType) type;
            Type[] arguments = parameterized.getActualTypeArguments();
            Type[] resolved = new Type[arguments.length];
            boolean changed = false;
            for (int i = 0; i < arguments.length; i++) {
                resolved[i] = resolve(arguments[i], bindings, visiting);
                if (resolved[i] != arguments[i]) {
                    changed = true;
                }
            }
            return changed
                    ? new ParameterizedTypeImpl(
                            (Class<?>) parameterized.getRawType(),
                            resolved,
                            parameterized.getOwnerType())
                    : type;
        }
        if (type instanceof GenericArrayType) {
            Type component = ((GenericArrayType) type).getGenericComponentType();
            Type resolved = resolve(component, bindings, visiting);
            return resolved == component ? type : new GenericArrayTypeImpl(resolved);
        }
        if (type instanceof WildcardType) {
            WildcardType wildcard = (WildcardType) type;
            return new WildcardTypeImpl(
                    resolveAll(wildcard.getUpperBounds(), bindings, visiting),
                    resolveAll(wildcard.getLowerBounds(), bindings, visiting)
            );
        }
        return type;
    }

    private static Type[] resolveAll(
            Type[] types,
            Map<TypeVariable<?>, Type> bindings,
            Set<TypeVariable<?>> visiting
    ) {
        Type[] resolved = new Type[types.length];
        for (int i = 0; i < types.length; i++) {
            resolved[i] = resolve(types[i], bindings, visiting);
        }
        return resolved;
    }

    /** 参数化类型的最小实现，供 Jackson 读取实际类型实参。 */
    private static final class ParameterizedTypeImpl implements ParameterizedType {

        private final Class<?> rawType;
        private final Type[] arguments;
        private final Type ownerType;

        ParameterizedTypeImpl(Class<?> rawType, Type[] arguments, Type ownerType) {
            this.rawType = rawType;
            this.arguments = arguments.clone();
            this.ownerType = ownerType;
        }

        @Override
        public Type[] getActualTypeArguments() {
            return arguments.clone();
        }

        @Override
        public Type getRawType() {
            return rawType;
        }

        @Override
        public Type getOwnerType() {
            return ownerType;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof ParameterizedType)) {
                return false;
            }
            ParameterizedType that = (ParameterizedType) other;
            return rawType.equals(that.getRawType())
                    && java.util.Arrays.equals(arguments, that.getActualTypeArguments())
                    && (ownerType == null
                        ? that.getOwnerType() == null
                        : ownerType.equals(that.getOwnerType()));
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.hashCode(arguments)
                    ^ rawType.hashCode()
                    ^ (ownerType == null ? 0 : ownerType.hashCode());
        }

        @Override
        public String toString() {
            StringBuilder text = new StringBuilder(rawType.getName());
            if (arguments.length > 0) {
                text.append('<');
                for (int i = 0; i < arguments.length; i++) {
                    if (i > 0) {
                        text.append(", ");
                    }
                    text.append(arguments[i].getTypeName());
                }
                text.append('>');
            }
            return text.toString();
        }
    }

    /** 泛型数组类型的最小实现（T[]）。 */
    private static final class GenericArrayTypeImpl implements GenericArrayType {

        private final Type componentType;

        GenericArrayTypeImpl(Type componentType) {
            this.componentType = componentType;
        }

        @Override
        public Type getGenericComponentType() {
            return componentType;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof GenericArrayType
                    && componentType.equals(((GenericArrayType) other).getGenericComponentType());
        }

        @Override
        public int hashCode() {
            return componentType.hashCode();
        }

        @Override
        public String toString() {
            return componentType.getTypeName() + "[]";
        }
    }

    /** 通配符类型的最小实现（? extends / ? super）。 */
    private static final class WildcardTypeImpl implements WildcardType {

        private final Type[] upperBounds;
        private final Type[] lowerBounds;

        WildcardTypeImpl(Type[] upperBounds, Type[] lowerBounds) {
            this.upperBounds = upperBounds.clone();
            this.lowerBounds = lowerBounds.clone();
        }

        @Override
        public Type[] getUpperBounds() {
            return upperBounds.clone();
        }

        @Override
        public Type[] getLowerBounds() {
            return lowerBounds.clone();
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof WildcardType)) {
                return false;
            }
            WildcardType that = (WildcardType) other;
            return java.util.Arrays.equals(upperBounds, that.getUpperBounds())
                    && java.util.Arrays.equals(lowerBounds, that.getLowerBounds());
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.hashCode(upperBounds)
                    ^ java.util.Arrays.hashCode(lowerBounds);
        }

        @Override
        public String toString() {
            if (lowerBounds.length > 0) {
                return "? super " + lowerBounds[0].getTypeName();
            }
            if (upperBounds.length > 0 && !Object.class.equals(upperBounds[0])) {
                return "? extends " + upperBounds[0].getTypeName();
            }
            return "?";
        }
    }
}
