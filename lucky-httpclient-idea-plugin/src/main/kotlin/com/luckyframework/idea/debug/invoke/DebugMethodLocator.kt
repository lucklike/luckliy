package com.luckyframework.idea.debug.invoke

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.luckyframework.idea.navigator.LuckyGenericTypes

/**
 * 调试目标 → PsiMethod 的反查。
 *
 * 调试目标只保存组件类名、方法名与参数擦除类型名；方法可能声明在父接口/
 * 父类中，参数类型也要按组件类的泛型实参替换后才能与目标比较。
 * 同名重载必须用完整擦除签名区分，只按参数个数取第一个会落到错误的方法。
 */
object DebugMethodLocator {

    /**
     * 在 [psiClass] 及其父类型中定位方法。
     *
     * [parameterTypes] 一般是组件视角的擦除名（[DebugTarget.displayParameterTypes]，
     * Jump to Source 传入）；会话/历史保存的是声明视角的 [DebugTarget.parameterTypes]
     * （如父接口类型变量擦除后的 Object），组件视角匹配失败时再按原类型
     * 比较一次，仍无法区分时取第一个重载。
     */
    fun find(psiClass: PsiClass, methodName: String, parameterTypes: List<String>): PsiMethod? {
        val candidates = psiClass.findMethodsByName(methodName, true)
            .filter { it.parameterList.parametersCount == parameterTypes.size }
        if (candidates.size <= 1) {
            return candidates.firstOrNull()
        }
        return candidates.firstOrNull { erasedParameterNames(it, psiClass) == parameterTypes }
            ?: candidates.firstOrNull { erasedParameterNames(it, null) == parameterTypes }
            ?: candidates.first()
    }

    /** 方法参数的擦除类型名；[owner] 非空时按组件类视角替换继承的泛型实参。 */
    private fun erasedParameterNames(method: PsiMethod, owner: PsiClass?): List<String> {
        val substitutor = LuckyGenericTypes.substitutorFor(method, owner)
        return method.parameterList.parameters.map { parameter ->
            LuckyGenericTypes.erasedTypeName(
                LuckyGenericTypes.substitute(parameter.type, substitutor)
            )
        }
    }
}
