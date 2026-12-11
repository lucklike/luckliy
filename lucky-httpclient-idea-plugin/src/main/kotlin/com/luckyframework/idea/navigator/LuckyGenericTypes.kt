package com.luckyframework.idea.navigator

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiEllipsisType
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.PsiWildcardType
import com.intellij.psi.util.TypeConversionUtil

/**
 * 组件类视角下的泛型实参替换。
 *
 * 继承方法声明在父接口/父类中，参数与返回值引用的是父类型的类型变量
 * （如 `BaseDBApi<E>` 的 `E`）。导航栏与调试页展示签名时必须先沿组件类
 * 的祖先链把 `E` 映射成实际实参（`BaseDBApi<User>` → `User`），
 * 否则类型会退化为擦除后的 `Object`。
 */
object LuckyGenericTypes {

    /**
     * 方法在 [owner] 视角下的类型参数替换器。
     *
     * 声明类就是组件类时没有实参可映射（组件自身的类型参数保持原样），
     * 返回 [PsiSubstitutor.EMPTY]；owner 缺失时同样不做替换。
     */
    fun substitutorFor(method: PsiMethod, owner: PsiClass?): PsiSubstitutor {
        val declaring = method.containingClass ?: return PsiSubstitutor.EMPTY
        if (owner == null || declaring == owner || !owner.isInheritor(declaring, true)) {
            return PsiSubstitutor.EMPTY
        }
        return TypeConversionUtil.getSuperClassSubstitutor(
            declaring,
            owner,
            PsiSubstitutor.EMPTY
        )
    }

    /**
     * 递归替换类型中的类型变量；空替换器直接返回原类型。
     *
     * 平台替换器只保证对类型参数本身生效，`List<E>` 这类外部泛型类型的
     * 实参需要逐层替换后重建类型，否则继承方法的签名仍会暴露 `E`。
     */
    fun substitute(type: PsiType, substitutor: PsiSubstitutor): PsiType =
        if (substitutor === PsiSubstitutor.EMPTY) type else substitutedType(type, substitutor)

    /**
     * 运行期擦除类型名，与 launcher 侧 `Class#getTypeName()` 的比对规则对齐。
     *
     * 嵌套类输出 binary name（`p.Outer$Inner`），数组保留 `[]`；
     * 类型变量按最左 extends 上界擦除（JLS 4.6）：`<E extends BaseEntity>`
     * 运行期是 `BaseEntity`，无上界才是 Object。继承方法的类型先经 [substitute]
     * 替换后再取名，才能得到组件类的实际擦除类型。
     */
    fun erasedTypeName(type: PsiType): String = erasedTypeName(type, HashSet())

    /**
     * 类型变量的运行期擦除是它的最左 extends 上界；[visiting] 阻断
     * `<T extends Comparable<T>>` 这类自引用上界，避免无限递归。
     */
    private fun erasedBoundOf(
        parameter: PsiTypeParameter,
        visiting: MutableSet<PsiTypeParameter>
    ): String {
        if (!visiting.add(parameter)) {
            return OBJECT_TYPE
        }
        try {
            val bound = parameter.extendsListTypes.firstOrNull() ?: return OBJECT_TYPE
            return erasedTypeName(bound, visiting)
        } finally {
            visiting.remove(parameter)
        }
    }

    private fun erasedTypeName(type: PsiType, visiting: MutableSet<PsiTypeParameter>): String = when (type) {
        is PsiPrimitiveType -> type.canonicalText
        is PsiEllipsisType -> erasedTypeName(type.componentType, visiting) + "[]"
        is PsiArrayType -> erasedTypeName(type.componentType, visiting) + "[]"
        is PsiClassType -> when (val resolved = type.resolve()) {
            // 类型变量在 PSI 中是解析到 PsiTypeParameter 的 PsiClassType，
            // qualifiedName 为 null，必须在这里按上界擦除
            is PsiTypeParameter -> erasedBoundOf(resolved, visiting)
            else -> resolved?.let { binaryNameOf(it) } ?: type.canonicalText.substringBefore('<')
        }
        is PsiWildcardType -> type.extendsBound?.let { erasedTypeName(it, visiting) } ?: OBJECT_TYPE
        is PsiTypeParameter -> erasedBoundOf(type, visiting)
        else -> type.canonicalText.substringBefore('<')
    }

    /**
     * PSI 规范名（`p.Outer.Inner`）→ 运行期 binary name（`p.Outer$Inner`）。
     *
     * 匿名类/局部类没有稳定的 binary name，返回 null 让调用方退回 canonicalText。
     */
    private fun binaryNameOf(psiClass: PsiClass): String? {
        val names = ArrayList<String>()
        var root: PsiClass? = null
        var current: PsiClass? = psiClass
        while (current != null) {
            names.add(0, current.name ?: return null)
            root = current
            current = current.containingClass
        }
        val rootQualifiedName = root?.qualifiedName ?: return null
        val rootName = root.name ?: return null
        // 默认包没有包名前缀；顶层类名与 qualifiedName 相同时无法 removeSuffix
        val packageName = rootQualifiedName.removeSuffix(".$rootName")
            .takeIf { it != rootQualifiedName }
            .orEmpty()
        val binaryName = names.joinToString("$")
        return if (packageName.isEmpty()) binaryName else "$packageName.$binaryName"
    }

    private fun substitutedType(type: PsiType, substitutor: PsiSubstitutor): PsiType {
        if (type is PsiArrayType) {
            val component = substitutedType(type.componentType, substitutor)
            return if (component === type.componentType) type else PsiArrayType(component)
        }
        if (type is PsiWildcardType) {
            val bound = type.bound ?: return type
            val substituted = substitutedType(bound, substitutor)
            if (substituted === bound) {
                return type
            }
            return if (type.isExtends) {
                PsiWildcardType.createExtends(type.manager, substituted)
            } else {
                PsiWildcardType.createSuper(type.manager, substituted)
            }
        }
        val classType = type as? PsiClassType ?: return type
        val resolved = classType.resolveGenerics()
        val psiClass = resolved.element ?: return classType
        // 类型变量（如父接口的 E）本身不是 PsiType，而是被 class type 引用
        if (psiClass is PsiTypeParameter) {
            return substitutor.substitute(psiClass) ?: classType
        }
        if (classType.isRaw || psiClass.typeParameters.isEmpty()) {
            return classType
        }
        val factory = JavaPsiFacade.getElementFactory(psiClass.project)
        val arguments = Array(psiClass.typeParameters.size) { index ->
            val parameter = psiClass.typeParameters[index]
            val argument = resolved.substitutor.substitute(parameter)
                ?: factory.createType(parameter)
            substitutedType(argument, substitutor)
        }
        return factory.createType(psiClass, *arguments)
    }

    private const val OBJECT_TYPE = "java.lang.Object"
}
