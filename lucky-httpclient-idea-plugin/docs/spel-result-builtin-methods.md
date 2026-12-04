# Result 表达式内置开箱方法清单

> 适用位置：调试窗口 **Result 页 → JSON 模式 → SpEL 表达式求值框**
> 生效范围：只对以 `#root` 求值的结果表达式启用；注解上的 SpEL 保持真实 Spring 语义，**不会**启用这些方法
> 与 JDK 方法的关系：先按真实类型解析方法，找不到时才使用本文方法；因此 `BigDecimal.abs()`、`String.substring()` 等仍调用 JDK 原生实现

补全列表里还会出现 `List`、`Map`、`String`、`Number` 的原生方法（`size()`、`get()`、`substring()`、`intValue()` 等），本文只整理引擎额外提供的开箱方法。

> 回归测试：本文示例逐条对应 `src/test/kotlin/com/luckyframework/idea/spel/evaluator/ResultBuiltinDocumentationTest.kt`；修改文档示例时应同步更新测试。

## 示例数据

除特别说明外，示例基于以下结果 JSON：

```json
{
  "records": [
    {"id": 15, "type": "a", "name": "Alpha"},
    {"id": 5,  "type": "b", "name": "Beta"},
    {"id": 7,  "type": "b", "name": "Gamma"}
  ],
  "matrix": [[1, 2], [3]],
  "price": 12.345,
  "value": 16,
  "negative": -12.345,
  "big": 1.0E7,
  "amount": 1234.5
}
```

`number` 表示结果会自动还原成 `Int`、`Long`、`Double` 或 `BigInteger`；`Any?` 表示可能是任意 JSON 值或 `null`。

> 时间示例中的 `timestamp` 指 `2026-12-03 16:45:00` 在当前系统默认时区下的毫秒时间戳。

---

## 1. 集合（数组 / List / Stream）

集合方法适用于 JSON 数组、Java `List`、数组和 `Stream`；`Map` 不适用。

### 1.1 聚合

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `count()` | 无 | `Int` | `records.count()` → `3` | 元素个数 |
| `sum()` | 无 | `number` | `records.![id].sum()` → `27` | 元素必须都是数值；空集合为 `0` |
| `average()` | 无 | `Double?` | `records.![id].average()` → `9.0` | 空集合为 `null` |
| `avg()` | 无 | `Double?` | `records.![id].avg()` → `9.0` | `average()` 的运行时别名，补全不展示 |
| `max()` | 无 | `number?` | `records.![id].max()` → `15` | 数值最大值；空集合为 `null` |
| `min()` | 无 | `number?` | `records.![id].min()` → `5` | 数值最小值；空集合为 `null` |

### 1.2 排序、去重、分组

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `order()` | 无 | `List<Any?>` | `records.![id].order()` → `[5, 7, 15]` | 按元素自身排序；数值按大小，其它按文本，`null` 排最后 |
| `order(fields...)` | `String...` 字段名 | `List<Any?>` | `records.order('type', 'id').![id]` → `[15, 5, 7]` | 按字段顺序逐级升序比较 |
| `orderDesc()` | 无 | `List<Any?>` | `records.![id].orderDesc()` → `[15, 7, 5]` | 按元素自身降序；`null` 排最前 |
| `orderDesc(fields...)` | `String...` 字段名 | `List<Any?>` | `records.orderDesc('type', 'id').![id]` → `[7, 5, 15]` | 按字段顺序逐级降序比较 |
| `sort()` / `sortDesc()` | 同 `order` / `orderDesc` | `List<Any?>` | `records.![id].sort()` → `[5, 7, 15]` | 运行时别名，补全不展示 |
| `distinct()` | 无 | `List<Any?>` | `records.![id].distinct()` → `[15, 5, 7]` | 按元素整体 JSON 结构去重，保留首次出现 |
| `distinct(fields...)` | `String...` 字段名 | `List<Any?>` | `records.distinct('type').![id]` → `[15, 5]` | 按字段值组合去重，保留首次出现 |
| `unique()` | 同 `distinct` | `List<Any?>` | `records.![type].unique()` → `["a", "b"]` | `distinct()` 的运行时别名，补全不展示 |
| `groupBy(fields...)` | `String...` 至少一个字段名 | `Map<String, Any>` | `records.groupBy('type')` → `{"a": [...], "b": [...]}` | 单字段返回 `{值: 记录列表}`；多字段返回逐层嵌套 Map |
| `groupBy('type', 'id')` | 多字段 | `Map<String, Any>` | 结果为 `{"a": {"15": [...]}, "b": {"5": [...], "7": [...]}}` | 字段顺序即嵌套顺序；键按字段值转字符串，缺失字段为 `"null"` |
| `orderBy(fields...)` | `String...` 字段名 | `List<Any?>` | `records.orderBy('id').![id]` → `[5, 7, 15]` | 与 `order(fields...)` 等价，保留兼容写法 |
| `orderByDesc(fields...)` | `String...` 字段名 | `List<Any?>` | `records.orderByDesc('id').![id]` → `[15, 7, 5]` | 与 `orderDesc(fields...)` 等价 |
| `distinctBy(fields...)` | `String...` 字段名 | `List<Any?>` | `records.distinctBy('type').![id]` → `[15, 5]` | 与 `distinct(fields...)` 等价 |

### 1.3 截取、定位、拼接

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `first()` | 无 | `Any?` | `records.first().name` → `"Alpha"` | 空集合为 `null` |
| `last()` | 无 | `Any?` | `records.last().name` → `"Gamma"` | 空集合为 `null` |
| `reverse()` | 无 | `List<Any?>` | `records.reverse().![id]` → `[7, 5, 15]` | 反转元素顺序 |
| `limit(count)` | `int` 数量 | `List<Any?>` | `records.limit(2).![id]` → `[15, 5]` | 取前 N 个元素 |
| `skip(count)` | `int` 数量 | `List<Any?>` | `records.skip(1).![id]` → `[5, 7]` | 跳过前 N 个元素 |
| `takeLast(count)` | `int` 数量 | `List<Any?>` | `records.takeLast(2).![id]` → `[5, 7]` | 取末尾 N 个元素 |
| `dropLast(count)` | `int` 数量 | `List<Any?>` | `records.dropLast(1).![id]` → `[15, 5]` | 去掉末尾 N 个元素 |
| `elementAt(index)` | `int` 下标 | `Any?` | `records.elementAt(1).name` → `"Beta"` | 下标从 0 开始；越界为 `null` |
| `chunk(size)` | `int` 分块大小 | `List<List<Any?>>` | `records.chunk(2).size()` → `2` | 按大小分块；`size <= 0` 按 `1` 处理 |
| `join(separator?)` | `String` 分隔符，默认 `","` | `String` | `records.![name].join(',')` → `"Alpha,Beta,Gamma"` | 字符串元素原样拼接，其它元素先转 JSON |
| `flatten()` | 无 | `List<Any?>` | `matrix.flatten()` → `[1, 2, 3]` | 只展开一层集合/数组/Stream |

### 1.4 集合运算

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `union(other)` | 集合，如 `{'c'}` | `List<Any?>` | `records.![type].union({'c'})` → `["a", "b", "c"]` | 合并后按整体结构去重，保留首次出现 |
| `intersect(other)` | 集合 | `List<Any?>` | `records.![type].intersect({'b', 'c'})` → `["b"]` | 保留当前集合中同时存在于 `other` 的元素并去重 |
| `difference(other)` | 集合 | `List<Any?>` | `records.![type].difference({'b'})` → `["a"]` | 保留当前集合中不在 `other` 的元素并去重 |

### 1.5 按字段聚合

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `sumBy(field)` | `String` 字段名 | `number` | `records.sumBy('id')` → `27` | 字段值必须都是数值；空集合为 `0` |
| `averageBy(field)` | `String` 字段名 | `Double?` | `records.averageBy('id')` → `9.0` | 空集合为 `null` |
| `maxBy(field)` | `String` 字段名 | `Any?` | `records.maxBy('id').name` → `"Alpha"` | 返回字段值最大的原始元素；空集合为 `null` |
| `minBy(field)` | `String` 字段名 | `Any?` | `records.minBy('id').name` → `"Beta"` | 返回字段值最小的原始元素；空集合为 `null` |
| `countBy(field)` | `String` 字段名 | `Map<String, Int>` | `records.countBy('type')` → `{"a": 1, "b": 2}` | 按字段值计数，保持首次出现顺序；缺失字段计为 `"null"` |

---

## 2. 字符串

字符串方法只对 `CharSequence`（通常是 `String`）生效。

### 2.1 截取、补齐、大小写

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `take(count)` | `int` 数量 | `String` | `'abcdef'.take(3)` → `"abc"` | 取前 N 个字符；不足时返回原串 |
| `takeLast(count)` | `int` 数量 | `String` | `'abcdef'.takeLast(2)` → `"ef"` | 取末尾 N 个字符 |
| `drop(count)` | `int` 数量 | `String` | `'abcdef'.drop(2)` → `"cdef"` | 去掉前 N 个字符 |
| `dropLast(count)` | `int` 数量 | `String` | `'abcdef'.dropLast(2)` → `"abcd"` | 去掉末尾 N 个字符 |
| `padStart(length, pad?)` | `int` 总长度；`String` 填充串，默认空格 | `String` | `'abc'.padStart(5, '*')` → `"**abc"` | 左侧补齐到指定长度 |
| `padEnd(length, pad?)` | `int` 总长度；`String` 填充串，默认空格 | `String` | `'abc'.padEnd(5, '-')` → `"abc--"` | 右侧补齐到指定长度 |
| `removePrefix(prefix)` | `String` 前缀 | `String` | `'prefix-body'.removePrefix('prefix-')` → `"body"` | 存在前缀时移除 |
| `removeSuffix(suffix)` | `String` 后缀 | `String` | `'body.txt'.removeSuffix('.txt')` → `"body"` | 存在后缀时移除 |
| `capitalize()` | 无 | `String` | `'hello'.capitalize()` → `"Hello"` | 首字母大写 |
| `uncapitalize()` | 无 | `String` | `'Hello'.uncapitalize()` → `"hello"` | 首字母小写 |
| `reverse()` | 无 | `String` | `'abc'.reverse()` → `"cba"` | 反转字符串 |
| `normalizeSpace()` | 无 | `String` | `'  a   b   c  '.normalizeSpace()` → `"a b c"` | 去首尾空白并把连续空白压成一个空格 |
| `toCamel()` | 无 | `String` | `'user_name-Test'.toCamel()` → `"userNameTest"` | 下划线/中划线/空格分隔转小驼峰 |
| `toSnake()` | 无 | `String` | `'userNameTest'.toSnake()` → `"user_name_test"` | 转下划线命名 |
| `toKebab()` | 无 | `String` | `'userNameTest'.toKebab()` → `"user-name-test"` | 转中划线命名 |

### 2.2 查找、正则、校验

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `containsIgnoreCase(text)` | `String` 文本 | `Boolean` | `'Hello'.containsIgnoreCase('ELL')` → `true` | 忽略大小写包含 |
| `startsWithIgnoreCase(prefix)` | `String` 前缀 | `Boolean` | `'Hello'.startsWithIgnoreCase('he')` → `true` | 忽略大小写前缀 |
| `endsWithIgnoreCase(suffix)` | `String` 后缀 | `Boolean` | `'Hello'.endsWithIgnoreCase('LO')` → `true` | 忽略大小写后缀 |
| `find(regex)` | `String` 正则 | `String?` | `'abc123def'.find('\d+')` → `"123"` | 返回第一个匹配；无匹配为 `null` |
| `findAll(regex)` | `String` 正则 | `List<String>` | `'a1b22c333'.findAll('\d+')` → `["1", "22", "333"]` | 返回全部匹配 |
| `extract(regex, group?)` | `String` 正则；`int` 捕获组，默认 `1` | `String?` | `'id=42'.extract('id=(\d+)')` → `"42"` | 取第一个匹配的指定捕获组；无捕获组或 `group=0` 时取整个匹配 |
| `isEmail()` | 无 | `Boolean` | `'dev@example.com'.isEmail()` → `true` | 常用邮箱格式校验 |
| `isUrl()` | 无 | `Boolean` | `'https://example.com'.isUrl()` → `true` | `http`/`https`/`ftp` 地址校验 |
| `substringBefore(delimiter)` | `String` 分隔符 | `String` | `'a-b-c'.substringBefore('-')` → `"a"` | 第一个分隔符之前的部分 |
| `substringAfter(delimiter)` | `String` 分隔符 | `String` | `'a-b-c'.substringAfter('-')` → `"b-c"` | 第一个分隔符之后的部分 |
| `substringBeforeLast(delimiter)` | `String` 分隔符 | `String` | `'a-b-c'.substringBeforeLast('-')` → `"a-b"` | 最后一个分隔符之前的部分 |
| `substringAfterLast(delimiter)` | `String` 分隔符 | `String` | `'a-b-c'.substringAfterLast('-')` → `"c"` | 最后一个分隔符之后的部分 |
| `count(text)` | `String` 子串 | `Int` | `'banana'.count('an')` → `2` | 非重叠出现次数；空子串返回 `0` |
| `truncate(maxLength)` | `int` 最大长度 | `String` | `'abcdef'.truncate(3)` → `"abc..."` | 超出长度时截断并追加 `...` |

> SpEL 字符串不处理反斜杠转义，正则直接写单反斜杠，例如 `'\d+'`。

### 2.3 类型转换与数字格式化

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `toInt()` | 无 | `Int` | `'12'.toInt()` → `12` | 失败抛出异常 |
| `toLong()` | 无 | `Long` | `'12'.toLong()` → `12` | 失败抛出异常 |
| `toDouble()` | 无 | `Double` | `'12.5'.toDouble()` → `12.5` | 失败抛出异常 |
| `toDecimal()` | 无 | `BigDecimal` | `'12.50'.toDecimal()` → `12.50` | 保留小数位；失败抛出异常 |
| `toBoolean()` | 无 | `Boolean` | `'true'.toBoolean()` → `true` | 只接受严格的 `true` / `false`（区分大小写） |
| `isNumber()` | 无 | `Boolean` | `'12.5'.isNumber()` → `true` | 能否按数字解析 |
| `formatNumber(pattern)` | `String` DecimalFormat 格式 | `String` | `'12.345'.formatNumber('#,##0.00')` → `"12.35"` | 按 `DecimalFormat` 格式化数字字符串 |

### 2.4 时间格式化

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `formatTime(pattern, inputPattern?)` | `String` 输出格式；`String` 输入格式，可选 | `String` | `'2026-12-03 16:45:00'.formatTime('yyyy/MM/dd')` → `"2026/12/03"` | 输出格式使用 `DateTimeFormatter` 语法 |
| `formatTime(pattern, inputPattern)` | 显式输入格式 | `String` | `'2026-12-03 16:45:00'.formatTime('yyyyMMdd', 'yyyy-MM-dd HH:mm:ss')` → `"20261203"` | 适用于非纯数字文本；纯数字文本仍按时间戳处理 |
| `toTimestamp(inputPattern?)` | `String` 输入格式，可选 | `Long` | `'2026-12-03 16:45:00'.toTimestamp()` → 毫秒时间戳 | 纯数字 10 位按秒、其余按毫秒；日期文本解析为毫秒 |
| `toDateString()` | 无 | `String` | `'2026-12-03 16:45:00'.toDateString()` → `"2026-12-03"` | 等价于 `formatTime('yyyy-MM-dd')` |
| `toDateTimeString()` | 无 | `String` | `'2026-12-03 16:45:00'.toDateTimeString()` → `"2026-12-03 16:45:00"` | 等价于 `formatTime('yyyy-MM-dd HH:mm:ss')` |
| `toTimeString()` | 无 | `String` | `'2026-12-03 16:45:00'.toTimeString()` → `"16:45:00"` | 等价于 `formatTime('HH:mm:ss')` |

字符串时间未指定输入格式时，会依次尝试 ISO 格式和常见格式：

```text
yyyy-MM-dd'T'HH:mm:ss.SSS
yyyy-MM-dd'T'HH:mm:ss
yyyy-MM-dd HH:mm:ss.SSS
yyyy-MM-dd HH:mm:ss
yyyy-MM-dd HH:mm
yyyy-MM-dd
yyyy/MM/dd HH:mm:ss
yyyy/MM/dd
```

> 纯数字字符串会优先当作时间戳处理（10 位按秒、其余按毫秒），不会自动按 `yyyyMMdd` / `yyyyMMddHHmmss` 解析；纯数字日期请改用带分隔符的写法。

---

## 3. 数值

数值方法适用于 `Int`、`Long`、`Double`、`BigDecimal`、`BigInteger` 等 `Number`。

### 3.1 取整、区间与数学运算

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `abs()` | 无 | `number` | `negative.abs()` → `12.345` | 绝对值 |
| `negate()` | 无 | `number` | `negative.negate()` → `12.345` | 取相反数 |
| `round(scale?)` | `int` 小数位，默认 `0` | `number` | `price.round()` → `12`；`price.round(1)` → `12.3` | 四舍五入（HALF_UP） |
| `floor()` | 无 | `number` | `price.floor()` → `12` | 向下取整（向负无穷） |
| `ceil()` | 无 | `number` | `price.ceil()` → `13` | 向上取整（向正无穷） |
| `truncate()` | 无 | `number` | `price.truncate()` → `12` | 向零取整 |
| `roundUp(scale?)` | `int` 小数位，默认 `0` | `number` | `price.roundUp(2)` → `12.35` | 向正无穷方向保留小数位 |
| `roundDown(scale?)` | `int` 小数位，默认 `0` | `number` | `price.roundDown(2)` → `12.34` | 向负无穷方向保留小数位 |
| `clamp(min, max)` | `Number` 最小值、最大值 | `number` | `negative.abs().clamp(0, 12.3)` → `12.3` | 限制到闭区间 |
| `between(min, max)` | `Number` 最小值、最大值 | `Boolean` | `value.between(10, 20)` → `true` | 是否在闭区间内 |
| `isInteger()` | 无 | `Boolean` | `value.isInteger()` → `true`；`price.isInteger()` → `false` | 是否为整数 |
| `pow(exponent)` | `int` 指数 | `number` | `value.pow(2)` → `256` | 幂运算 |
| `sqrt()` | 无 | `number` | `value.sqrt()` → `4` | 平方根 |
| `sign()` | 无 | `Int` | `price.sign()` → `1` | 符号：`-1`、`0`、`1` |

### 3.2 格式化

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `toFixed(scale?)` | `int` 小数位，默认 `2` | `String` | `price.toFixed(2)` → `"12.35"` | 固定小数位，四舍五入 |
| `toPlainString()` | 无 | `String` | `big.toPlainString()` → `"10000000"` | 不使用科学计数法 |
| `thousands()` | 无 | `String` | `amount.thousands()` → `"1,234.5"` | 千分位，最多两位小数（`#,##0.##`） |
| `format(pattern?)` | `String` DecimalFormat 格式，默认 `#,##0.##` | `String` | `amount.format('#,##0.00')` → `"1,234.50"` | 按 `DecimalFormat` 格式化 |
| `percent(scale?)` | `int` 小数位，默认 `2` | `String` | `price.percent()` → `"1234.5%"` | 乘以 100 后追加 `%`，去除无意义的尾零 |

### 3.3 时间快捷方式

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `formatTime(pattern)` | `String` 输出格式 | `String` | `timestamp.formatTime('yyyy-MM-dd HH:mm:ss')` → 格式化时间 | 数字按时间戳处理：10 位按秒级，其余按毫秒 |
| `toTimestamp()` | 无 | `Long` | `timestamp.toTimestamp()` → 数字本身的 Long 值 | 不做秒/毫秒单位换算 |
| `toDateString()` | 无 | `String` | `timestamp.toDateString()` → `"2026-12-03"` | 等价于 `formatTime('yyyy-MM-dd')` |
| `toDateTimeString()` | 无 | `String` | `timestamp.toDateTimeString()` → `"2026-12-03 16:45:00"` | 等价于 `formatTime('yyyy-MM-dd HH:mm:ss')` |
| `toTimeString()` | 无 | `String` | `timestamp.toTimeString()` → `"16:45:00"` | 等价于 `formatTime('HH:mm:ss')` |

---

## 4. 时间对象

`java.util.Date`、`LocalDate`、`LocalDateTime`、`LocalTime`、`ZonedDateTime`、`OffsetDateTime`、`Instant` 等对象同样支持以下方法：

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `formatTime(pattern)` | `String` 输出格式 | `String` | `T(LocalDate).of(2026, 12, 3).formatTime('yyyy/MM/dd')` → `"2026/12/03"` | 使用系统默认时区 |
| `toTimestamp()` | 无 | `Long` | `T(LocalDate).of(2026, 12, 3).toTimestamp()` → 毫秒时间戳 | `LocalDate` 按当天 0 点，`LocalTime` 按今天 |
| `toDateString()` | 无 | `String` | `T(LocalDate).of(2026, 12, 3).toDateString()` → `"2026-12-03"` | 等价于 `formatTime('yyyy-MM-dd')` |
| `toDateTimeString()` | 无 | `String` | `T(LocalDate).of(2026, 12, 3).toDateTimeString()` → `"2026-12-03 00:00:00"` | 等价于 `formatTime('yyyy-MM-dd HH:mm:ss')` |
| `toTimeString()` | 无 | `String` | `T(LocalDateTime).of(2026, 12, 3, 16, 45).toTimeString()` → `"16:45:00"` | 等价于 `formatTime('HH:mm:ss')` |

---

## 5. 通用方法（任意值）

除标注“仅字符串”的方法外，其余对字符串、数字、对象、数组都可用；输入不是字符串时，会先按 JSON 序列化再处理。

| 方法 | 参数 | 返回 | 示例 | 说明 |
|---|---|---|---|---|
| `toJson()` | 无 | `String` | `records.toJson()` → JSON 文本 | Gson 序列化；失败时退化为 `toString()` |
| `fromJson()` | 无（仅字符串） | `Any?` | `'{"id":1}'.fromJson()` → `{"id": 1.0}` | Gson 反序列化；非法 JSON 抛出异常 |
| `prettyJson()` | 无 | `String` | `records.prettyJson()` → 多行 JSON | 美化输出；字符串是 JSON 文本时先解析再美化 |
| `toJsonPretty()` | 无 | `String` | `records.toJsonPretty()` → 多行 JSON | 与 `prettyJson()` 同义 |
| `jsonPath(path)` | `String` 路径 | `Any?` | `records[0].jsonPath('$.name')` → `"Alpha"` | 支持 `$` 前缀、`.name`、`['name']`、`[0]`；缺失返回 `null`，字符串不是合法 JSON 时抛错 |
| `jsonPath(path)` | 同上 | `Any?` | `'{"data":{"ids":[1,2,3]}}'.jsonPath('data.ids[2]')` → `3.0` | 字符串会先解析为 JSON；数字按 Gson 语义为 `Double` |
| `md5()` | 无 | `String` | `'abc'.md5()` → `"900150983cd24fb0d6963f7d28e17f72"` | UTF-8 输入，32 位小写十六进制 |
| `sha1()` | 无 | `String` | `'abc'.sha1()` → `"a9993e364706816aba3e25717850c26c9cd0d89d"` | SHA-1，40 位小写十六进制 |
| `sha256()` | 无 | `String` | `'abc'.sha256()` → `"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"` | SHA-256，64 位小写十六进制 |
| `base64()` | 无 | `String` | `'abc'.base64()` → `"YWJj"` | UTF-8 后做标准 Base64 编码 |
| `base64Decode()` | 无（仅字符串） | `String` | `'YWJj'.base64Decode()` → `"abc"` | 非法 Base64 抛出异常 |
| `urlEncode()` | 无 | `String` | `'a b'.urlEncode()` → `"a+b"` | `application/x-www-form-urlencoded`，UTF-8 |
| `urlDecode()` | 无（仅字符串） | `String` | `'a+b'.urlDecode()` → `"a b"` | 解码 URL 参数 |
| `hex()` | 无（仅字符串） | `String` | `'abc'.hex()` → `"616263"` | UTF-8 字节转小写十六进制 |

---

## 6. 行为说明

### 6.1 字段与多字段

- 字段名按 JSON 对象（`Map`）的 key 读取；元素不是对象时，字段类方法会抛出“要求元素是 JSON 对象”的异常。
- 多字段排序、去重、分组都按**参数顺序**决定优先级，所有字段使用同一方向。
- 字段缺失时按 `null` 处理：升序排序排最后，降序排序排最前；分组/计数键为字符串 `"null"`。
- `distinct`、`union`、`intersect`、`difference` 按 JSON 结构比较，对象的字段顺序不同也视为同一个值。

### 6.2 空集合

| 方法 | 空集合结果 |
|---|---|
| `sum()` / `sumBy(field)` | `0` |
| `average()` / `avg()` / `averageBy(field)` | `null` |
| `max()` / `min()` / `maxBy(field)` / `minBy(field)` | `null` |
| `first()` / `last()` / `elementAt(index)` | `null` |
| `count()` / `countBy(field)` | `0` / `{}` |
| `join()` | `""` |

### 6.3 别名

补全只展示主名称，以下别名在运行时可用：

| 别名 | 等价方法 |
|---|---|
| `avg()` | `average()` |
| `sort()` / `sortDesc()` | `order()` / `orderDesc()` |
| `unique()` | `distinct()` |

### 6.4 作用域

这些方法只在 Result 页 JSON 模式的表达式框里生效（引擎以 `#root` 求值）。注解属性里的 `#{...}` 仍然遵循真实 Spring SpEL：没有这些方法时按“找不到方法”报错。

### 6.5 补全中的同名方法

补全列表同时包含目标类型的 JDK 原生方法，例如：

- 集合：`size()`、`isEmpty()`、`get()`、`contains()`、`indexOf()`、`subList()`
- 字符串：`length()`、`substring()`、`trim()`、`split()`、`replace()`、`matches()`
- 数值：`intValue()`、`longValue()`、`doubleValue()`
- Map：`size()`、`keySet()`、`values()`、`entrySet()`、`containsKey()`

这些方法由 JDK 直接执行，不在本文清单内；与本文方法同名时优先使用 JDK 实现。

`stream()`、`forEach()` 依赖 lambda 或匿名内部类，SpEL 无法书写，补全中已隐藏；对应的聚合、排序、去重、分组请直接使用本文的集合方法。
