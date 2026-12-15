package com.luckyframework.idea.spel.highlight

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.PlainSyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.luckyframework.idea.spel.LuckyIcons
import javax.swing.Icon

/**
 * 颜色设置页：分别配置 SpEL、Spring 环境变量与备用线程池语法元素的文本样式（design D8）。
 */
class SpelColorSettingsPage : ColorSettingsPage {

    override fun getAttributeDescriptors(): Array<AttributesDescriptor> = DESCRIPTORS

    override fun getColorDescriptors(): Array<ColorDescriptor> = ColorDescriptor.EMPTY_ARRAY

    override fun getDisplayName(): String = DISPLAY_NAME

    override fun getIcon(): Icon = LuckyIcons.Logo

    override fun getHighlighter(): SyntaxHighlighter = PlainSyntaxHighlighter()

    /**
     * 示例文本中的标签到文本属性键的映射。
     *
     * 平台预览器用 [com.intellij.application.options.colors.highlighting.HighlightsExtractor]
     * 提取示例文本中的 `<tag>...</tag>` 并按当前配色方案渲染，属性修改后
     * 预览会重建，因此这里的颜色会随上方各项设置实时变化。
     */
    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey>? = HIGHLIGHT_TAGS

    override fun getDemoText(): String = """
        <comment>// Request phase: root variables, functions, properties, strings, numbers and operators</comment>
        <annotation>@Get</annotation><jpunct>(</jpunct><jstring>"http://</jstring><delimiter>#{</delimiter><variable>#host</variable><delimiter>}</delimiter><jstring>/api/</jstring><delimiter>#{</delimiter><variable>#id</variable><delimiter>}</delimiter><jstring>?t=</jstring><delimiter>#{</delimiter><variable>#time</variable><paren>()</paren> <operator>+</operator> <variable>#offset</variable><delimiter>}</delimiter><jstring>&name=</jstring><delimiter>#{</delimiter><variable>#user</variable><operator>?.</operator><property>name</property> <operator>+</operator> <string>'abc'</string> <operator>+</operator> <number>1</number><delimiter>}</delimiter><jstring>")</jstring>
        <jtype>User</jtype> <jmethod>query</jmethod><jpunct>(</jpunct><annotation>@Param</annotation><jpunct>(</jpunct><jstring>"id"</jstring><jpunct>)</jpunct> <jtype>String</jtype> <jparam>keyword</jparam><jpunct>);</jpunct>

        <comment>// Response phase: response variables</comment>
        <annotation>@Retryable</annotation><jpunct>(</jpunct><jattr>condition</jattr> <jpunct>=</jpunct> <jstring>"</jstring><delimiter>#{</delimiter><root>${'$'}status${'$'}</root> <operator>>=</operator> <number>500</number><delimiter>}</delimiter><jstring>")</jstring>
        <jtype>User</jtype> <jmethod>retry</jmethod><jpunct>();</jpunct>

        <comment>// Type references, bean references and keywords</comment>
        <delimiter>#{</delimiter><type>T(java.util.ArrayList)</type><property>.class</property><property>.name</property> <operator>==</operator> <bean>@userMapper</bean><function>.toString</function><paren>()</paren> <keyword>and</keyword> <keyword>true</keyword><delimiter>}</delimiter>

        <comment>// Collection selection ?[]/^[]/$[] and projection ![]</comment>
        <delimiter>#{</delimiter><root>users</root><delimiter>.</delimiter><selection>?[</selection><root>active</root><selection>]</selection><delimiter>.</delimiter><projection>![</projection><root>name</root><projection>]</projection> <operator>+</operator> <root>users</root><delimiter>.</delimiter><selection>^[</selection><root>active</root><selection>]</selection><delimiter>.</delimiter><selection>$[</selection><root>active</root><selection>]</selection><delimiter>}</delimiter>

        <comment>// Spring environment placeholder: ${'$'}{key} resolves from the Spring environment with its own colors</comment>
        <annotation>@Get</annotation><jpunct>(</jpunct><jstring>"http://</jstring><phDelimiter>${'$'}{</phDelimiter><ph>api.host</ph><phDelimiter>}</phDelimiter><jstring>:</jstring><phDelimiter>${'$'}{</phDelimiter><ph>api.port</ph><phDelimiter>:</phDelimiter><phDefault>8080</phDefault><phDelimiter>}</phDelimiter><jstring>/users")</jstring>
        <jtype>User</jtype> <jmethod>list</jmethod><jpunct>(</jpunct><annotation>@Param</annotation><jpunct>(</jpunct><jstring>"page"</jstring><jpunct>)</jpunct> <jkeyword>int</jkeyword> <jparam>page</jparam><jpunct>);</jpunct>

        <comment>// Async executor pool name in @Async / @AsyncExecutor</comment>
        <annotation>@Async</annotation><jpunct>(</jpunct><jstring>"</jstring><asyncPool>luckyPool</asyncPool><jstring>")</jstring>
        <jtype>User</jtype> <jmethod>run</jmethod><jpunct>();</jpunct>
    """.trimIndent()

    companion object {

        const val DISPLAY_NAME = "Lucky HttpClient"

        private val HIGHLIGHT_TAGS: Map<String, TextAttributesKey> = mapOf(
            "comment" to DefaultLanguageHighlighterColors.LINE_COMMENT,
            "annotation" to DefaultLanguageHighlighterColors.METADATA,
            "jstring" to DefaultLanguageHighlighterColors.STRING,
            "jtype" to DefaultLanguageHighlighterColors.KEYWORD,
            "jkeyword" to DefaultLanguageHighlighterColors.KEYWORD,
            "jmethod" to DefaultLanguageHighlighterColors.FUNCTION_DECLARATION,
            "jattr" to DefaultLanguageHighlighterColors.INSTANCE_FIELD,
            "jparam" to DefaultLanguageHighlighterColors.INSTANCE_FIELD,
            "jpunct" to SpelTextAttributes.DELIMITER,
            "variable" to SpelTextAttributes.VARIABLE,
            "function" to SpelTextAttributes.FUNCTION,
            "property" to SpelTextAttributes.PROPERTY,
            "root" to SpelTextAttributes.ROOT_VARIABLE,
            "type" to SpelTextAttributes.TYPE,
            "bean" to SpelTextAttributes.BEAN,
            "string" to SpelTextAttributes.STRING,
            "number" to SpelTextAttributes.NUMBER,
            "operator" to SpelTextAttributes.OPERATOR,
            "selection" to SpelTextAttributes.SELECTION,
            "projection" to SpelTextAttributes.PROJECTION,
            "keyword" to SpelTextAttributes.KEYWORD,
            "delimiter" to SpelTextAttributes.DELIMITER,
            "paren" to SpelTextAttributes.PARENTHESES,
            "ph" to SpelTextAttributes.SPRING_PLACEHOLDER,
            "phDefault" to SpelTextAttributes.SPRING_PLACEHOLDER_DEFAULT,
            "phDelimiter" to SpelTextAttributes.SPRING_PLACEHOLDER_DELIMITER,
            "asyncPool" to SpelTextAttributes.ASYNC_EXECUTOR_POOL
        )

        private val DESCRIPTORS: Array<AttributesDescriptor> = arrayOf(
            AttributesDescriptor("SpEL variable", SpelTextAttributes.VARIABLE),
            AttributesDescriptor("SpEL function", SpelTextAttributes.FUNCTION),
            AttributesDescriptor("SpEL property", SpelTextAttributes.PROPERTY),
            AttributesDescriptor("SpEL root variable", SpelTextAttributes.ROOT_VARIABLE),
            AttributesDescriptor("SpEL type reference", SpelTextAttributes.TYPE),
            AttributesDescriptor("SpEL bean reference", SpelTextAttributes.BEAN),
            AttributesDescriptor("SpEL string", SpelTextAttributes.STRING),
            AttributesDescriptor("SpEL number", SpelTextAttributes.NUMBER),
            AttributesDescriptor("SpEL operator", SpelTextAttributes.OPERATOR),
            AttributesDescriptor("SpEL selection marker", SpelTextAttributes.SELECTION),
            AttributesDescriptor("SpEL projection marker", SpelTextAttributes.PROJECTION),
            AttributesDescriptor("SpEL keyword", SpelTextAttributes.KEYWORD),
            AttributesDescriptor("SpEL delimiter", SpelTextAttributes.DELIMITER),
            AttributesDescriptor("SpEL parentheses", SpelTextAttributes.PARENTHESES),
            AttributesDescriptor("Spring environment placeholder", SpelTextAttributes.SPRING_PLACEHOLDER),
            AttributesDescriptor("Spring environment placeholder default value", SpelTextAttributes.SPRING_PLACEHOLDER_DEFAULT),
            AttributesDescriptor("Spring environment placeholder delimiter", SpelTextAttributes.SPRING_PLACEHOLDER_DELIMITER),
            AttributesDescriptor("Async executor pool name", SpelTextAttributes.ASYNC_EXECUTOR_POOL)
        )
    }
}
