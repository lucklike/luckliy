package com.luckyframework.idea.debug.invoke

import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiDocCommentOwner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEllipsisType
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.PsiWildcardType
import com.intellij.psi.javadoc.PsiDocComment
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.TypeConversionUtil
import com.luckyframework.idea.spel.metadata.ParamNameResolver
import java.beans.Introspector

/**
 * 把 PsiMethod 的参数转换成调试侧的类型模型。
 *
 * 参数名与运行期对齐：优先 @Param 合并值，缺失时回退到编译期参数名。
 * typeName 使用擦除泛型后的全限定名，供 launcher 定位重载方法；
 * genericTypeName 保留泛型实参，供 Label 模式的 Java 代码骨架使用。
 *
 * 对象参数会递归展开非静态字段（record 用 record component），列表记录元素结构，
 * 供表单直接生成子输入框、JSON 模式生成带注释的骨架；展开有深度与环检测，
 * JDK/Kotlin 内置类型不展开，避免把 LocalDate 的内部字段画到表单上。
 * 同时递归检查 Jackson 创建入口，不能由 JSON 构造的参数/字段会把
 * [DebugParameter.jsonCreatable] 置为 false，调试窗口据此默认使用 Java 代码。
 */
class DebugParameterCollector(
    private val names: ParamNameResolver = ParamNameResolver()
) {

    /** class 类 → sources 源码类的缓存；同一个类的多个字段只查一次。 */
    private val sourceClassCache = HashMap<PsiClass, PsiClass?>()

    fun collect(method: PsiMethod): List<DebugParameter> {
        // 依赖库里的接口方法只有 class PSI，Javadoc 要从 sources 取
        val docMethod = javadocOwnerOf(method) as? PsiMethod
        val methodDoc = docMethod?.docComment ?: method.docComment
        val docParameters = docMethod?.parameterList?.parameters.orEmpty()
        return method.parameterList.parameters.mapIndexed { index, parameter ->
            buildParameter(
                index = index,
                name = names.resolve(parameter) ?: parameter.name,
                type = parameter.type,
                // @param 按源码参数名匹配；class PSI 里的参数名可能是 arg0
                description = paramDescription(
                    methodDoc,
                    docParameters.getOrNull(index)?.name ?: parameter.name
                ),
                visited = emptySet(),
                depth = 0,
                required = true,
                // 方法参数允许用 Java 代码构造接口/抽象类实例
                allowCode = true,
                // 参数表单只展开可反序列化的字段，getter 计算属性不能填
                includeGetters = false,
                // 参数上的 JSR-380 约束在表单/JSON/Label 三种模式里本地校验
                owner = parameter
            )
        }
    }

    /**
     * 返回值结构：与参数同样展开字段，供 Result 的 JSON 字段注释使用。
     *
     * 返回值不参与表单与协议编码，[index] 固定为 0、名称固定为 `result`；
     * void 与无法解析的返回值返回 null，调用方按「没有字段文档」处理。
     */
    fun collectReturnType(method: PsiMethod): DebugParameter? {
        val type = method.returnType ?: return null
        if (type.canonicalText == "void") {
            return null
        }
        return buildParameter(
            index = 0,
            name = "result",
            type = type,
            description = null,
            visited = emptySet(),
            depth = 0,
            required = false,
            // 返回值 JSON 会包含没有字段的 getXxx/isXxx 属性，注释也要覆盖
            includeGetters = true
        )
    }

    private fun buildParameter(
        index: Int,
        name: String,
        type: PsiType,
        description: String?,
        visited: Set<String>,
        depth: Int,
        required: Boolean,
        includeGetters: Boolean,
        allowCode: Boolean = false,
        owner: PsiModifierListOwner? = null
    ): DebugParameter {
        val enumClass = enumClassOf(type)
        val unsupported = unsupportedReasonOf(type)
        val kind = kindOf(type, enumClass, unsupported, allowCode)
        val fields = if (kind == DebugParameterKind.OBJECT) {
            fieldsOf(type, visited, depth, includeGetters)
        } else {
            emptyList()
        }
        val element = if (kind == DebugParameterKind.LIST) {
            elementOf(type, visited, depth, includeGetters)
        } else {
            null
        }
        val mapValue = if (kind == DebugParameterKind.MAP) {
            mapValueOf(type, visited, depth, includeGetters)
        } else {
            null
        }
        return DebugParameter(
            index = index,
            name = name,
            typeName = erasedName(type),
            genericTypeName = genericNameOf(type),
            kind = kind,
            enumConstants = enumConstantsOf(enumClass),
            required = required,
            unsupportedReason = unsupported,
            description = description,
            fields = fields,
            element = element,
            jsonCreatable = jsonCreatableOf(kind, type, fields, element, mapValue),
            mapValue = mapValue,
            validationRules = validationRulesOf(owner)
        )
    }

    /**
     * 对象字段：record 优先用 record component，普通类用含继承的全部字段。
     *
     * 静态字段与 serialVersionUID 不参与反序列化，直接跳过；
     * 同名的泛型嵌套类型通过 [visited] 断开环，避免无限展开。
     */
    private fun fieldsOf(
        type: PsiType,
        visited: Set<String>,
        depth: Int,
        includeGetters: Boolean
    ): List<DebugParameter> {
        val classType = type as? PsiClassType ?: return emptyList()
        // 带泛型的字段要按实际类型实参替换 T，否则 PageResult<T>.records 只能看到 Object
        val resolved = classType.resolveGenerics()
        val psiClass = resolved.element ?: return emptyList()
        if (psiClass.isEnum || psiClass.isAnnotationType || !isUserType(psiClass)) {
            return emptyList()
        }
        val qualified = psiClass.qualifiedName ?: return emptyList()
        if (depth >= MAX_FIELD_DEPTH || qualified in visited) {
            return emptyList()
        }
        val nestedVisited = visited + qualified
        val substitutor = resolved.substitutor
        val recordDoc = javadocOwnerOf(psiClass).docComment
        val components = psiClass.recordComponents
        if (components.isNotEmpty()) {
            return components.mapIndexed { index, component ->
                buildField(
                    index = index,
                    name = component.name,
                    type = substitutor.substitute(component.type) ?: component.type,
                    description = descriptionOf(component, paramDescription(recordDoc, component.name)),
                    visited = nestedVisited,
                    depth = depth + 1,
                    includeGetters = includeGetters,
                    owner = component
                )
            }
        }
        val fields = psiClass.allFields
            .filter { field ->
                !field.hasModifierProperty(PsiModifier.STATIC) &&
                    field.name != "serialVersionUID" &&
                    !field.name.contains('$')
            }
            .mapIndexed { index, field ->
                // 父类字段可能引用父类的类型参数，先取子类到父类的类型映射再替换
                val declaring = field.containingClass
                val fieldSubstitutor = if (declaring != null && declaring != psiClass) {
                    TypeConversionUtil.getSuperClassSubstitutor(declaring, psiClass, substitutor)
                } else {
                    substitutor
                }
                buildField(
                    index = index,
                    name = field.name,
                    type = fieldSubstitutor.substitute(field.type) ?: field.type,
                    description = descriptionOf(field, null),
                    visited = nestedVisited,
                    depth = depth + 1,
                    includeGetters = includeGetters,
                    owner = field
                )
            }
        if (!includeGetters) {
            return fields
        }
        // 返回值 JSON 还会带上 getXxx/isXxx 计算属性，它们没有字段，注释取 getter 的 Javadoc
        val names = fields.mapTo(HashSet()) { it.name }
        return fields + getterPropertiesOf(psiClass, substitutor, nestedVisited, depth, names)
    }

    /**
     * getter 派生属性：JSON 里会出现没有对应字段的 `getXxx`/`isXxx` 属性。
     *
     * 属性名按 JavaBeans 规则去掉 get/is 前缀，与 Jackson 的序列化名一致；
     * 已有同名字段的 getter 不重复添加，`is` 只接受布尔返回类型。
     */
    private fun getterPropertiesOf(
        psiClass: PsiClass,
        substitutor: PsiSubstitutor,
        visited: Set<String>,
        depth: Int,
        names: MutableSet<String>
    ): List<DebugParameter> {
        val properties = ArrayList<DebugParameter>()
        for (method in psiClass.allMethods) {
            val declaring = method.containingClass ?: continue
            // Object#getClass 之类的 JDK 方法不是业务属性
            if (!isUserType(declaring)) {
                continue
            }
            val name = propertyNameOf(method) ?: continue
            if (name in names) {
                continue
            }
            names.add(name)
            val returnType = method.returnType ?: continue
            val methodSubstitutor = if (declaring != psiClass) {
                TypeConversionUtil.getSuperClassSubstitutor(declaring, psiClass, substitutor)
            } else {
                substitutor
            }
            properties += buildField(
                index = -1,
                name = name,
                type = methodSubstitutor.substitute(returnType) ?: returnType,
                description = descriptionOf(method, null),
                visited = visited,
                depth = depth + 1,
                includeGetters = true,
                owner = method
            )
        }
        return properties
    }

    /** JavaBeans 属性名：`getFoo`/`isFoo` → `foo`；不符合 getter 形状时返回 null。 */
    private fun propertyNameOf(method: PsiMethod): String? {
        if (method.isConstructor || method.hasModifierProperty(PsiModifier.STATIC)) {
            return null
        }
        if (method.parameterList.parameters.isNotEmpty()) {
            return null
        }
        val returnType = method.returnType ?: return null
        if (returnType.canonicalText == "void") {
            return null
        }
        val name = method.name
        val raw = when {
            name.length > 3 && name.startsWith("get") -> name.substring(3)
            name.length > 2 && name.startsWith("is") && isBooleanType(returnType) -> name.substring(2)
            else -> return null
        }
        return Introspector.decapitalize(raw)
    }

    private fun isBooleanType(type: PsiType): Boolean = when (erasedName(type)) {
        "boolean", "java.lang.Boolean" -> true
        else -> false
    }

    private fun buildField(
        index: Int,
        name: String,
        type: PsiType,
        description: String?,
        visited: Set<String>,
        depth: Int,
        includeGetters: Boolean,
        owner: PsiModifierListOwner? = null
    ): DebugParameter = buildParameter(
        index = index,
        name = name,
        type = type,
        description = description,
        visited = visited,
        depth = depth,
        required = false,
        includeGetters = includeGetters,
        owner = owner
    )

    /** 列表元素结构；数组/可变参数取组件类型，容器取首个类型参数。 */
    private fun elementOf(
        type: PsiType,
        visited: Set<String>,
        depth: Int,
        includeGetters: Boolean
    ): DebugParameter? {
        val elementType = when (type) {
            is PsiEllipsisType -> type.componentType
            is PsiArrayType -> type.componentType
            is PsiClassType -> type.parameters.firstOrNull()
            else -> null
        } ?: return null
        return buildParameter(
            index = -1,
            name = "element",
            type = elementType,
            description = null,
            visited = visited,
            depth = depth + 1,
            required = false,
            includeGetters = includeGetters
        )
    }

    /** Map 值结构；取第二个类型参数，未参数化时返回 null。 */
    private fun mapValueOf(
        type: PsiType,
        visited: Set<String>,
        depth: Int,
        includeGetters: Boolean
    ): DebugParameter? {
        val valueType = (type as? PsiClassType)?.parameters?.getOrNull(1) ?: return null
        return buildParameter(
            index = -1,
            name = "value",
            type = valueType,
            description = null,
            visited = visited,
            depth = depth + 1,
            required = false,
            includeGetters = includeGetters
        )
    }

    /**
     * 能否由 JSON 反序列化出实例。
     *
     * 对象要求自身有 Jackson 创建入口且所有字段可解析；列表与 Map 还要看
     * 元素/值结构。只有递归检查才能在上层对象里发现内层不可构造的类型，
     * 避免默认进入 Json 模式后执行期才报错。
     */
    private fun jsonCreatableOf(
        kind: DebugParameterKind,
        type: PsiType,
        fields: List<DebugParameter>,
        element: DebugParameter?,
        mapValue: DebugParameter?
    ): Boolean = when (kind) {
        DebugParameterKind.CODE, DebugParameterKind.UNSUPPORTED -> false
        DebugParameterKind.OBJECT -> jsonInstantiable(type) && fields.all { it.jsonCreatable }
        DebugParameterKind.LIST -> element?.jsonCreatable ?: true
        DebugParameterKind.MAP -> mapValue?.jsonCreatable ?: true
        else -> true
    }

    /**
     * 具体类型是否有 Jackson 可用于创建实例的入口。
     *
     * 用户类型只有 record、带 @JsonDeserialize 自定义反序列化、无参构造或
     * @JsonCreator 时才能由 JSON 构造；没有入口时只能改用 Java 代码。
     * JDK/框架类型不展开字段，一律交给 Jackson 的转换器处理。
     */
    private fun jsonInstantiable(type: PsiType): Boolean {
        val psiClass = (type as? PsiClassType)?.resolve() ?: return true
        if (!isUserType(psiClass)) {
            return true
        }
        if (psiClass.isRecord) {
            return true
        }
        if (hasJsonDeserializer(psiClass)) {
            return true
        }
        if (psiClass.isInterface || psiClass.hasModifierProperty(PsiModifier.ABSTRACT)) {
            // 多态类型带 @JsonTypeInfo 时 Jackson 会按类型标识构造具体子类
            return psiClass.modifierList?.annotations
                ?.any { it.isNamed(JSON_TYPE_INFO_ANNOTATION) } == true
        }
        // 非静态内部类需要外部实例，Jackson 无法单独构造
        if (psiClass.containingClass != null && !psiClass.hasModifierProperty(PsiModifier.STATIC)) {
            return false
        }
        val constructors = psiClass.constructors
        // 没有显式构造器时存在隐式无参构造
        if (constructors.isEmpty()) {
            return true
        }
        if (constructors.any { it.parameterList.parametersCount == 0 }) {
            return true
        }
        if (constructors.any { hasJsonCreator(it) }) {
            return true
        }
        return psiClass.methods.any {
            it.hasModifierProperty(PsiModifier.STATIC) && hasJsonCreator(it)
        }
    }

    /** 类级 @JsonDeserialize 指定了 using/builder 时，实例化交给自定义反序列化器。 */
    private fun hasJsonDeserializer(psiClass: PsiClass): Boolean {
        val annotation = psiClass.modifierList?.annotations
            ?.firstOrNull { it.isNamed(JSON_DESERIALIZE_ANNOTATION) }
            ?: return false
        return annotation.findDeclaredAttributeValue("using") != null ||
            annotation.findDeclaredAttributeValue("builder") != null
    }

    private fun hasJsonCreator(owner: PsiModifierListOwner): Boolean =
        owner.modifierList?.annotations?.any { it.isNamed(JSON_CREATOR_ANNOTATION) } == true

    /** 注解全限定名比对；未解析的注解按源码文本兜底（依赖库/测试夹具常见）。 */
    private fun PsiAnnotation.isNamed(qualifiedName: String): Boolean {
        if (this.qualifiedName == qualifiedName) {
            return true
        }
        val text = nameReferenceElement?.text ?: return false
        return text == qualifiedName || text == qualifiedName.substringAfterLast('.')
    }

    /** JDK/Kotlin 内置类型不展开字段：反序列化用的是转换器，不是字段名。 */
    private fun isUserType(psiClass: PsiClass): Boolean {
        val qualified = psiClass.qualifiedName ?: return false
        return NON_EXPANDABLE_PACKAGES.none { qualified.startsWith(it) }
    }

    /** 字段/参数说明：Javadoc 优先，其次常见文档注解。 */
    private fun descriptionOf(member: PsiElement, doc: String?): String? {
        if (!doc.isNullOrBlank()) {
            return doc
        }
        // 依赖库的 class PSI 没有 Javadoc，改用能读到源码注释的同名声明
        val docOwner = (member as? PsiDocCommentOwner)?.let { javadocOwnerOf(it) } ?: member
        val docText = docTextOf((docOwner as? PsiDocCommentOwner)?.docComment)
        if (!docText.isNullOrBlank()) {
            return docText
        }
        val annotations = (docOwner as? PsiModifierListOwner)?.modifierList?.annotations
        for (annotation in annotations.orEmpty()) {
            val attribute = DOC_ANNOTATIONS[annotation.qualifiedName] ?: continue
            val literal = annotation.findAttributeValue(attribute) as? PsiLiteralExpression
            val text = literal?.value as? String
            if (!text.isNullOrBlank()) {
                return text.trim()
            }
        }
        return null
    }

    /**
     * 找到能提供 Javadoc 的声明。
     *
     * 依赖库的 PSI 由 class 文件提供，成员上没有 Javadoc；先沿平台的源码导航
     * 找对应声明，再从同版本的 sources 里按类限定名取源码 PSI。
     * 找不到源码时原样返回，调用方按「没有说明」处理。
     */
    private fun javadocOwnerOf(owner: PsiDocCommentOwner): PsiDocCommentOwner {
        if (owner.docComment != null) {
            return owner
        }
        val navigation = owner.navigationElement
        if (navigation is PsiDocCommentOwner && navigation !== owner && navigation.docComment != null) {
            return navigation
        }
        return sourceOwnerOf(owner) ?: owner
    }

    /** 库声明对应的源码声明；源码 PSI 与非字段/类/方法声明直接返回 null。 */
    private fun sourceOwnerOf(owner: PsiDocCommentOwner): PsiDocCommentOwner? {
        val sourceClass = when (owner) {
            is PsiField -> owner.containingClass
            is PsiClass -> owner
            is PsiMethod -> owner.containingClass
            else -> null
        }?.let { sourceClassOf(it) } ?: return null
        return when (owner) {
            is PsiField -> sourceClass.findFieldByName(owner.name, false)
            is PsiMethod -> sourceClass.findMethodsByName(owner.name, false)
                .firstOrNull { hasSameSignature(it, owner) }
            else -> sourceClass
        }
    }

    /** 同名方法的重载匹配：参数个数与擦除后的类型文本一致。 */
    private fun hasSameSignature(source: PsiMethod, compiled: PsiMethod): Boolean {
        val sourceParameters = source.parameterList.parameters
        val compiledParameters = compiled.parameterList.parameters
        return sourceParameters.size == compiledParameters.size &&
            sourceParameters.indices.all {
                sourceParameters[it].type.canonicalText == compiledParameters[it].type.canonicalText
            }
    }

    /** 库类 → sources 中的源码类；同一类只查一次。 */
    private fun sourceClassOf(psiClass: PsiClass): PsiClass? {
        if (sourceClassCache.containsKey(psiClass)) {
            return sourceClassCache[psiClass]
        }
        val resolved = doSourceClassOf(psiClass)
        sourceClassCache[psiClass] = resolved
        return resolved
    }

    private fun doSourceClassOf(psiClass: PsiClass): PsiClass? {
        val qualifiedName = psiClass.qualifiedName ?: return null
        val classFile = psiClass.containingFile?.virtualFile ?: return null
        if (classFile.extension != "class") {
            return null
        }
        val fileIndex = ProjectFileIndex.getInstance(psiClass.project)
        if (!fileIndex.isInLibrary(classFile)) {
            return null
        }
        val relative = classFile.path.substringAfter("!/", "")
        if (!relative.endsWith(".class")) {
            return null
        }
        val sourceRelative = relative.removeSuffix(".class") + ".java"
        for (root in sourceRootsOf(classFile, fileIndex)) {
            val sourceFile = root.findFileByRelativePath(sourceRelative) ?: continue
            val psiFile = PsiManager.getInstance(psiClass.project).findFile(sourceFile) ?: continue
            val sourceClass = PsiTreeUtil.findChildrenOfType(psiFile, PsiClass::class.java)
                .firstOrNull { it.qualifiedName == qualifiedName }
            if (sourceClass != null) {
                return sourceClass
            }
        }
        return null
    }

    /**
     * 候选 sources 根：library 已 attach 的 sources，以及 jar 同目录的 `*-sources.jar`。
     *
     * Maven 仓库常备 sources jar，但 IDE 不一定把它挂进 library；按主编译 jar
     * 名字推导 sources jar 能覆盖这种未 attach 的情况。
     */
    private fun sourceRootsOf(classFile: VirtualFile, fileIndex: ProjectFileIndex): List<VirtualFile> {
        val roots = ArrayList<VirtualFile>()
        for (entry in fileIndex.getOrderEntriesForFile(classFile)) {
            val library = entry as? LibraryOrderEntry ?: continue
            roots += library.getRootFiles(OrderRootType.SOURCES)
        }
        val jarPath = classFile.path.removePrefix("jar://").substringBefore("!/")
        val jarFile = LocalFileSystem.getInstance().findFileByPath(jarPath)
        val sourcesJar = jarFile?.parent?.findChild(jarFile.name.removeSuffix(".jar") + "-sources.jar")
        if (sourcesJar != null) {
            JarFileSystem.getInstance().getJarRootForLocalFile(sourcesJar)?.let { roots += it }
        }
        return roots
    }

    private fun docTextOf(doc: PsiDocComment?): String? =
        doc?.descriptionElements
            ?.joinToString("") { it.text }
            ?.replace(WHITESPACE, " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    /** Javadoc 的 @param 说明；名称按源码参数名匹配，@Param 重命名不影响。 */
    private fun paramDescription(doc: PsiDocComment?, name: String): String? {
        val tag = doc?.findTagsByName("param")
            ?.firstOrNull { it.valueElement?.text == name }
            ?: return null
        // dataElements 的首项就是参数名，说明从第二项开始
        return tag.dataElements
            .drop(1)
            .joinToString("") { it.text }
            .replace(WHITESPACE, " ")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun kindOf(
        type: PsiType,
        enumClass: PsiClass?,
        unsupported: String?,
        allowCode: Boolean
    ): DebugParameterKind {
        if (unsupported != null) {
            return DebugParameterKind.UNSUPPORTED
        }
        if (enumClass != null) {
            return DebugParameterKind.ENUM
        }
        if (type is PsiArrayType) {
            return if (type.componentType is PsiPrimitiveType && type.componentType.canonicalText == "byte") {
                DebugParameterKind.BYTES
            } else {
                DebugParameterKind.LIST
            }
        }
        val basic = when (erasedName(type)) {
            "java.lang.String" -> DebugParameterKind.STRING
            "boolean", "java.lang.Boolean" -> DebugParameterKind.BOOLEAN
            "byte", "short", "int",
            "java.lang.Byte", "java.lang.Short", "java.lang.Integer" -> DebugParameterKind.INT
            "long", "java.lang.Long" -> DebugParameterKind.LONG
            "float", "double", "java.lang.Float", "java.lang.Double" -> DebugParameterKind.DOUBLE
            "char", "java.lang.Character" -> DebugParameterKind.CHAR
            "java.math.BigDecimal" -> DebugParameterKind.DECIMAL
            "java.math.BigInteger" -> DebugParameterKind.BIGINT
            "java.io.File", "java.nio.file.Path" -> DebugParameterKind.FILE
            // 流参数统一按字节读取：表单/JSON 里填 Base64 或选择本地文件
            "java.io.InputStream", "java.io.Reader" -> DebugParameterKind.BYTES
            "java.util.List", "java.util.Set", "java.util.Collection", "java.lang.Iterable" ->
                DebugParameterKind.LIST
            "java.util.Map" -> DebugParameterKind.MAP
            else -> DebugParameterKind.OBJECT
        }
        if (basic != DebugParameterKind.OBJECT) {
            return basic
        }
        // 接口与抽象类没有可反序列化的字段，交给 Label 模式的 Java 代码构造
        return if (allowCode && isCodeType(type)) DebugParameterKind.CODE else DebugParameterKind.OBJECT
    }

    /**
     * 是否只能通过 Java 代码构造实例的类型。
     *
     * 常见 JDK 接口继续按 JSON 处理：CharSequence/String 走文本，
     * Number/JsonNode 交给 Jackson 按目标类型转换，避免把普通参数变成代码参数。
     */
    private fun isCodeType(type: PsiType): Boolean {
        val psiClass = (type as? PsiClassType)?.resolve() ?: return false
        val qualified = psiClass.qualifiedName ?: return false
        if (qualified in JSON_CAPABLE_TYPES || psiClass.isAnnotationType) {
            return false
        }
        return psiClass.isInterface || psiClass.hasModifierProperty(PsiModifier.ABSTRACT)
    }

    private fun enumClassOf(type: PsiType): PsiClass? {
        val resolved = (type as? PsiClassType)?.resolve() ?: return null
        return if (resolved.isEnum) resolved else null
    }

    private fun enumConstantsOf(enumClass: PsiClass?): List<String> =
        enumClass?.fields
            ?.filterIsInstance<PsiEnumConstant>()
            ?.mapNotNull { it.name }
            ?: emptyList()

    private fun unsupportedReasonOf(type: PsiType): String? = when (erasedName(type)) {
        "org.springframework.web.multipart.MultipartFile" -> "P1 不支持文件上传参数"
        "org.springframework.beans.factory.ObjectProvider" -> "P1 不支持 ObjectProvider 参数"
        else -> null
    }

    /**
     * 擦除泛型后的运行期类型名。
     *
     * 嵌套类输出 binary name（`p.Outer$Inner`），与 launcher 侧
     * `Class#getTypeName()` 的比对规则对齐；源码骨架使用 [genericNameOf]
     * 的规范名（`p.Outer.Inner`），两者不能混用。
     * 数组保留 `[]` 后缀，可变参数与数组同样处理；
     * 类型变量与通配符一律退化为 Object，由 launcher 按 JSON 转换。
     */
    private fun erasedName(type: PsiType): String = when (type) {
        is PsiPrimitiveType -> type.canonicalText
        is PsiEllipsisType -> erasedName(type.componentType) + "[]"
        is PsiArrayType -> erasedName(type.componentType) + "[]"
        is PsiClassType -> when (val resolved = type.resolve()) {
            // 类型变量在 PSI 中是解析到 PsiTypeParameter 的 PsiClassType，
            // qualifiedName 为 null，必须在这里优先擦除为 Object
            is PsiTypeParameter -> "java.lang.Object"
            else -> resolved?.let { binaryNameOf(it) } ?: type.canonicalText.substringBefore('<')
        }
        is PsiWildcardType -> type.extendsBound?.let { erasedName(it) } ?: "java.lang.Object"
        is PsiTypeParameter -> "java.lang.Object"
        else -> type.canonicalText.substringBefore('<')
    }

    /**
     * PSI 规范名（`p.Outer.Inner`）→ 运行期 binary name（`p.Outer$Inner`）。
     *
     * launcher 用 `Class#getTypeName()` 比对参数类型，嵌套类在 class 文件里
     * 以 `$` 连接外部类；Java 源码的 import 仍用规范名，两者不能混用。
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

    /**
     * 带泛型实参的全限定类型名，只用于显示与 Label 模式的 Java 代码骨架。
     *
     * 与 [erasedName] 相对：类类型保留实际类型实参，通配符保留 `? extends`/
     * `? super` 结构；类型变量仍然擦除为 Object，否则生成的源码无法编译。
     */
    private fun genericNameOf(type: PsiType): String = when (type) {
        is PsiPrimitiveType -> type.canonicalText
        is PsiEllipsisType -> genericNameOf(type.componentType) + "[]"
        is PsiArrayType -> genericNameOf(type.componentType) + "[]"
        is PsiClassType -> when (val resolved = type.resolve()) {
            is PsiTypeParameter -> "java.lang.Object"
            else -> {
                val raw = resolved?.qualifiedName ?: type.canonicalText.substringBefore('<')
                val arguments = type.parameters
                if (arguments.isEmpty()) {
                    raw
                } else {
                    arguments.joinToString(", ", "$raw<", ">") { genericNameOf(it) }
                }
            }
        }
        is PsiWildcardType -> when {
            type.canonicalText == "?" -> "?"
            type.isSuper -> "? super " + (type.superBound?.let(::genericNameOf) ?: "java.lang.Object")
            else -> "? extends " + genericNameOf(type.extendsBound)
        }
        is PsiTypeParameter -> "java.lang.Object"
        else -> type.canonicalText.substringBefore('<')
    }

    /**
     * 参数/字段上的 Bean Validation 约束。
     *
     * 只收集插件能本地计算的常见约束；`@Valid` 级联由字段递归本身覆盖，
     * 不需要单独建规则。可解析的注解只认 javax/jakarta 与 Hibernate
     * Validator 三个命名空间，避免把同名业务注解误当成校验约束。
     */
    private fun validationRulesOf(owner: PsiModifierListOwner?): List<DebugValidationRule> {
        val annotations = owner?.modifierList?.annotations ?: return emptyList()
        return annotations.mapNotNull { annotation ->
            val qualified = annotation.qualifiedName
            val simple = qualified?.substringAfterLast('.')
                ?: annotation.nameReferenceElement?.text?.substringAfterLast('.')
                ?: return@mapNotNull null
            if (qualified != null && VALIDATION_PACKAGES.none { qualified.startsWith(it) }) {
                return@mapNotNull null
            }
            val kind = VALIDATION_ANNOTATIONS[simple] ?: return@mapNotNull null
            val attributes = VALIDATION_ATTRIBUTES[kind].orEmpty()
                .mapNotNull { name -> attributeValueOf(annotation, name)?.let { name to it } }
                .toMap()
            DebugValidationRule(kind, attributes)
        }
    }

    /** 注解属性值：优先常量求值（支持负数/常量引用），取不到时退回源码文本。 */
    private fun attributeValueOf(annotation: PsiAnnotation, name: String): String? {
        val value = annotation.findAttributeValue(name) ?: return null
        val evaluated = runCatching {
            JavaPsiFacade.getInstance(value.project)
                .constantEvaluationHelper
                .computeConstantExpression(value)
        }.getOrNull()
        return when (evaluated) {
            null -> value.text.removeSurrounding("\"")
            is String -> evaluated
            else -> evaluated.toString()
        }
    }

    private companion object {
        /** 字段递归深度上限：足够覆盖常见 DTO 嵌套，又能让失控的模型停下来。 */
        private const val MAX_FIELD_DEPTH = 3

        /** 这些包的字段是内部实现，反序列化不按字段名匹配，不展开。 */
        private val NON_EXPANDABLE_PACKAGES =
            listOf("java.", "javax.", "jdk.", "sun.", "com.sun.", "kotlin.", "org.jetbrains.")

        /** 常见接口文档注解：属性名 → 可读说明。 */
        private val DOC_ANNOTATIONS = mapOf(
            "io.swagger.v3.oas.annotations.media.Schema" to "description",
            "io.swagger.v3.oas.annotations.Parameter" to "description",
            "io.swagger.annotations.ApiModelProperty" to "value",
            "io.swagger.annotations.ApiParam" to "value"
        )

        /** 这些接口/抽象类型能由文本或 Jackson 直接转换，不当作代码参数。 */
        private val JSON_CAPABLE_TYPES = setOf(
            "java.lang.CharSequence",
            "java.lang.Number",
            "com.fasterxml.jackson.databind.JsonNode"
        )

        /** Jackson 2 的创建器与反序列化器注解，用于判断类型能否由 JSON 构造。 */
        private const val JSON_CREATOR_ANNOTATION =
            "com.fasterxml.jackson.annotation.JsonCreator"
        private const val JSON_DESERIALIZE_ANNOTATION =
            "com.fasterxml.jackson.databind.annotation.JsonDeserialize"
        private const val JSON_TYPE_INFO_ANNOTATION =
            "com.fasterxml.jackson.annotation.JsonTypeInfo"

        private val WHITESPACE = Regex("\\s+")

        /** Bean Validation 的三个常见命名空间；未解析的注解按简单名兜底。 */
        private val VALIDATION_PACKAGES = listOf(
            "javax.validation.constraints.",
            "jakarta.validation.constraints.",
            "org.hibernate.validator.constraints."
        )

        /** 注解简单名 → 本地校验规则。 */
        private val VALIDATION_ANNOTATIONS = mapOf(
            "NotNull" to DebugValidationKind.NOT_NULL,
            "NotEmpty" to DebugValidationKind.NOT_EMPTY,
            "NotBlank" to DebugValidationKind.NOT_BLANK,
            "Size" to DebugValidationKind.SIZE,
            "Length" to DebugValidationKind.LENGTH,
            "Min" to DebugValidationKind.MIN,
            "Max" to DebugValidationKind.MAX,
            "DecimalMin" to DebugValidationKind.DECIMAL_MIN,
            "DecimalMax" to DebugValidationKind.DECIMAL_MAX,
            "Positive" to DebugValidationKind.POSITIVE,
            "PositiveOrZero" to DebugValidationKind.POSITIVE_OR_ZERO,
            "Negative" to DebugValidationKind.NEGATIVE,
            "NegativeOrZero" to DebugValidationKind.NEGATIVE_OR_ZERO,
            "Digits" to DebugValidationKind.DIGITS,
            "Pattern" to DebugValidationKind.PATTERN,
            "Email" to DebugValidationKind.EMAIL,
            "Range" to DebugValidationKind.RANGE
        )

        /** 各约束需要读取的注解属性；空集合表示无参数。 */
        private val VALIDATION_ATTRIBUTES = mapOf(
            DebugValidationKind.SIZE to setOf("min", "max"),
            DebugValidationKind.LENGTH to setOf("min", "max"),
            DebugValidationKind.MIN to setOf("value"),
            DebugValidationKind.MAX to setOf("value"),
            DebugValidationKind.DECIMAL_MIN to setOf("value", "inclusive"),
            DebugValidationKind.DECIMAL_MAX to setOf("value", "inclusive"),
            DebugValidationKind.DIGITS to setOf("integer", "fraction"),
            DebugValidationKind.PATTERN to setOf("regexp"),
            DebugValidationKind.RANGE to setOf("min", "max")
        )
    }
}
