package com.luckyframework.idea

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier

/**
 * HTTP 客户端接口的方法清单：自身声明的 + 从父接口/父类继承的。
 *
 * `PsiClass#methods` 只返回当前类声明的成员，而运行期代理按
 * `Class#getMethods` 调用，父类型声明的方法同样会被代理。导航树、
 * 调试目标与 `@StdHttpClient` 的 apiId 映射必须使用同一份清单，
 * 否则继承方法会出现「能展示、但路径或 YAML 配置解析不到」的分叉。
 *
 * 构造方法与静态方法不参与（静态成员不会被代理）；`Object` 的方法
 * （`equals`/`hashCode`/`toString` 等）不展示；被重写的方法只保留最派生
 * 的声明，同名重载全部保留。
 */
internal object LuckyApiMethods {

    fun of(psiClass: PsiClass): List<PsiMethod> {
        val signatures = HashSet<String>()
        val result = ArrayList<PsiMethod>()
        // 当前类声明在前，保证重写后的方法优先于父类型中的同名声明
        for (method in psiClass.methods + psiClass.allMethods) {
            if (method.isConstructor || method.hasModifierProperty(PsiModifier.STATIC)) {
                continue
            }
            if (method.containingClass?.qualifiedName == OBJECT) {
                continue
            }
            if (signatures.add(signatureOf(method))) {
                result += method
            }
        }
        return result
    }

    /** 重载按参数类型区分；返回值不参与，协变重写只保留最派生的声明。 */
    private fun signatureOf(method: PsiMethod): String =
        method.name + method.parameterList.parameters.joinToString(",", "(", ")") {
            it.type.canonicalText
        }

    private const val OBJECT = "java.lang.Object"
}
