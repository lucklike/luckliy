package com.luckyframework.idea.async

import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLiteralExpression

/**
 * 配置文件里备用池名的文本定位，跳转与重命名共用。
 *
 * properties 的池名是扁平键路径的一段（`...alternative.<name>.core-pool-size`），
 * 与子键在同一行；YAML 的池名是 mapping 的父键（`<name>:` 行），在子键之前。
 * [poolNameOffset] 按键偏移先在当前行找 properties 写法，再向上有限回看 YAML
 * 父键，只有前后字符能证明是独立键段时才采用，避免把注释里的同名子串当成池名。
 */
internal object AsyncExecutorConfigLocator {

    /** 配置文件中命中的池：池信息与池名在该文件中的文本偏移。 */
    class ConfigPoolHit(
        val name: String,
        val pool: AsyncExecutorPool,
        val startOffset: Int
    )

    /**
     * 池名在配置文件中的偏移。
     *
     * properties 里池名与子键在同一行，取行内的池名段；YAML 里池名在子键
     * 之前的一行，向上有限回看。`"name":` / `name:` / `name.` 都算独立键段。
     */
    fun poolNameOffset(text: String, poolName: String, keyOffset: Int): Int? {
        val safeOffset = keyOffset.coerceIn(0, text.length)
        val lineStart = text.lastIndexOf('\n', safeOffset - 1) + 1
        val lineEnd = text.indexOf('\n', safeOffset).let { if (it < 0) text.length else it }
        // 1) 同一行：properties 的完整键路径
        val line = text.substring(lineStart, lineEnd)
        var index = line.indexOf(poolName)
        while (index >= 0) {
            if (isPoolNameToken(line, index, poolName.length)) {
                return lineStart + index
            }
            index = line.indexOf(poolName, index + 1)
        }
        // 2) YAML：池名在子键之前的一行
        val limit = maxOf(0, safeOffset - POOL_NAME_LOOKBACK)
        index = text.lastIndexOf(poolName, lineStart - 1)
        while (index >= limit) {
            if (isPoolNameToken(text, index, poolName.length)) {
                return index
            }
            index = text.lastIndexOf(poolName, index - 1)
        }
        return null
    }

    /**
     * 光标位于配置文件中的池名文本或该池的任一属性行内时返回命中信息。
     *
     * 池名键是声明位置；属性行（`core-pool-size` 等）没有独立语义，光标
     * 停在那里发起重命名时同样按所属池处理，避免用户必须精确点在池名上。
     */
    fun poolAt(file: PsiFile, offset: Int): ConfigPoolHit? {
        if (!isConfigFile(file) || DumbService.isDumb(file.project)) {
            return null
        }
        val virtualFile = file.virtualFile ?: return null
        val text = file.text
        if (text.isEmpty()) {
            return null
        }
        for (pool in AsyncExecutorPoolIndex.poolsOf(file)) {
            for (definition in pool.definitions) {
                if (definition.file != virtualFile) {
                    continue
                }
                val start = poolNameOffset(text, pool.name, definition.keyOffset) ?: continue
                if (offset in start until (start + pool.name.length)) {
                    return ConfigPoolHit(pool.name, pool, start)
                }
                val lineStart = text.lastIndexOf('\n', definition.keyOffset - 1) + 1
                val lineEnd = text.indexOf('\n', definition.keyOffset)
                    .let { if (it < 0) text.length else it }
                if (offset in lineStart until lineEnd) {
                    return ConfigPoolHit(pool.name, pool, start)
                }
            }
        }
        return null
    }

    /**
     * 配置键元素（YAML 的 `<name>:` 键、properties 的整行键）对应的池。
     *
     * 用元素文本范围覆盖池名区间判定，YAML 的子键、properties 的其它行
     * 都不会误命中；YAML 带引号的键由元素范围覆盖引号后的池名段。
     */
    fun poolAtElement(element: PsiElement): ConfigPoolHit? {
        val file = element.containingFile ?: return null
        if (element is PsiLiteralExpression) {
            return null
        }
        if (!isConfigFile(file) || DumbService.isDumb(element.project)) {
            return null
        }
        val virtualFile = file.virtualFile ?: return null
        val text = file.text
        if (text.isEmpty()) {
            return null
        }
        for (pool in AsyncExecutorPoolIndex.poolsOf(element)) {
            for (definition in pool.definitions) {
                if (definition.file != virtualFile) {
                    continue
                }
                val start = poolNameOffset(text, pool.name, definition.keyOffset) ?: continue
                val end = start + pool.name.length
                if (element.textRange.contains(start) && element.textRange.contains(end - 1)) {
                    return ConfigPoolHit(pool.name, pool, start)
                }
            }
        }
        return null
    }

    fun isConfigFile(file: PsiFile): Boolean {
        val name = file.name
        return name.endsWith(".yml", ignoreCase = true) ||
            name.endsWith(".yaml", ignoreCase = true) ||
            name.endsWith(".properties", ignoreCase = true)
    }

    /** 池名前后必须是段分隔符与冒号/引号/点，证明它是独立的键段。 */
    private fun isPoolNameToken(text: String, index: Int, length: Int): Boolean {
        val before = text.getOrNull(index - 1)
        if (before != null && before !in POOL_NAME_DELIMITERS && before != '.') {
            return false
        }
        val after = text.getOrNull(index + length)
        return after == ':' || after == '"' || after == '\'' || after == '.'
    }

    /** 向上回看池名行的最大字符数：只覆盖同一配置段内的子键。 */
    private const val POOL_NAME_LOOKBACK = 4000

    private const val POOL_NAME_DELIMITERS = "\n\r \t\"'"
}
