package com.luckyframework.idea.debug.entity

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/**
 * Lombok 注解属性设置的项目级存储。
 *
 * 实体生成弹窗里每个注解行右侧齿轮按钮配置的属性会写到这里，持久化到
 * `.idea/lucky-entity-lombok.xml`，下次打开弹窗时作为默认值沿用；
 * 只保存与 Lombok 默认值不同的非空配置，全部为默认时不落盘。
 * exclude/ofFields 按生成类 id 分别存储。
 */
@State(name = "LuckyLombokAttributeSettings", storages = [Storage("lucky-entity-lombok.xml")])
@Service(Service.Level.PROJECT)
internal class LombokAttributeSettingsService(private val project: Project) :
    PersistentStateComponent<LombokAttributeSettingsService.State> {

    /** XML 持久化状态；平台要求无参构造与可变属性。 */
    class State {
        var entries: MutableList<PersistedEntry> = ArrayList()
    }

    /** 单个注解的属性快照。 */
    class PersistedEntry {
        var annotation: String = ""
        var callSuper: Boolean = false
        var excludeByClass: MutableList<PersistedClassFields> = ArrayList()
        var ofFieldsByClass: MutableList<PersistedClassFields> = ArrayList()
        var includeFieldNames: Boolean = false
        var doNotUseGetters: Boolean = false
        var onlyExplicitlyIncluded: Boolean = false
        var access: String? = null
        var toBuilder: Boolean = false
        var builderMethodName: String = ""
        var buildMethodName: String = ""
        var staticConstructor: String = ""
    }

    /** 某个生成类的 exclude/ofFields 字段名；[fields] 用逗号分隔存储。 */
    class PersistedClassFields {
        var classId: Int = 0
        var fields: String = ""
    }

    /** 内存中的当前配置；键为注解，值为该注解的属性设置。 */
    private var attributes: Map<LombokAnnotation, LombokAttributeSettings> = emptyMap()

    /** 当前已保存的属性设置快照。 */
    fun snapshot(): Map<LombokAnnotation, LombokAttributeSettings> = attributes

    /** 写入新的属性设置；仅保留非默认项，供 [getState] 生成持久化状态。 */
    fun update(newAttributes: Map<LombokAnnotation, LombokAttributeSettings>) {
        attributes = newAttributes.filterValues { !it.isBlank }
    }

    override fun getState(): State = State().apply {
        attributes.forEach { (key, settings) ->
            entries.add(
                PersistedEntry().apply {
                    annotation = key.name
                    callSuper = settings.callSuper
                    settings.excludeByClass.forEach { (classId, fields) ->
                        if (fields.isNotEmpty()) {
                            excludeByClass.add(classFieldsOf(classId, fields))
                        }
                    }
                    settings.ofFieldsByClass.forEach { (classId, fields) ->
                        if (fields.isNotEmpty()) {
                            ofFieldsByClass.add(classFieldsOf(classId, fields))
                        }
                    }
                    includeFieldNames = settings.includeFieldNames
                    doNotUseGetters = settings.doNotUseGetters
                    onlyExplicitlyIncluded = settings.onlyExplicitlyIncluded
                    access = settings.access?.name
                    toBuilder = settings.toBuilder
                    builderMethodName = settings.builderMethodName
                    buildMethodName = settings.buildMethodName
                    staticConstructor = settings.staticConstructor
                }
            )
        }
    }

    override fun loadState(state: State) {
        val loaded = LinkedHashMap<LombokAnnotation, LombokAttributeSettings>()
        state.entries.forEach { entry ->
            val annotation = LombokAnnotation.entries.firstOrNull { it.name == entry.annotation } ?: return@forEach
            val settings = LombokAttributeSettings(
                callSuper = entry.callSuper,
                excludeByClass = toClassMap(entry.excludeByClass),
                ofFieldsByClass = toClassMap(entry.ofFieldsByClass),
                includeFieldNames = entry.includeFieldNames,
                doNotUseGetters = entry.doNotUseGetters,
                onlyExplicitlyIncluded = entry.onlyExplicitlyIncluded,
                access = entry.access?.let { name -> LombokAccessLevel.entries.firstOrNull { it.name == name } },
                toBuilder = entry.toBuilder,
                builderMethodName = entry.builderMethodName,
                buildMethodName = entry.buildMethodName,
                staticConstructor = entry.staticConstructor
            )
            if (!settings.isBlank) {
                loaded[annotation] = settings
            }
        }
        attributes = loaded
    }

    private fun classFieldsOf(classId: Int, values: List<String>): PersistedClassFields =
        PersistedClassFields().apply {
            this.classId = classId
            fields = values.joinToString(",")
        }

    private fun toClassMap(list: List<PersistedClassFields>): Map<Int, List<String>> {
        val map = LinkedHashMap<Int, List<String>>()
        list.forEach { item ->
            val fields = item.fields.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (fields.isNotEmpty()) {
                map[item.classId] = fields
            }
        }
        return map
    }

    companion object {
        fun getInstance(project: Project): LombokAttributeSettingsService = project.service()
    }
}
