# Auto-JetTools

<p align="center">
  <img src="src/main/resources/META-INF/pluginIcon@2x.png" width="80" height="80" alt="Auto-JetTools Logo">
</p>

Auto-JetTools 是一个 IntelliJ IDEA 工具插件，提供 JSON／Proto 格式化和本地 Java 方法调用。它可以把代码编辑器、运行控制台或终端日志中选中的 JSON 或十六进制 Proto 数据快速格式化到右侧工具窗，也支持在工具窗中直接输入和编辑 JSON。

## 功能

- IDEA 右侧的“Auto-JetTools”工具窗使用左侧图标切换格式化页和 Java 方法调用页。
- 在项目源码中的 Java 方法上右键可打开调用标签，按参数名分别填写值，使用本地 Java 调试会话或应用内登记的调用组件执行。
- 选中代码、运行日志或终端日志后，按 `Alt+K` 格式化到右侧工具窗。
- 选中十六进制 Protobuf wire 数据后，按 `Alt+L` 输出无 schema 的字段结构。
- 工具窗顶部提供“格式化 Proto”按钮，可直接格式化输入框中的完整十六进制内容。
- 支持普通 JSON Object、Array 以及基础 JSON 值。
- 支持带外层引号的转义 JSON，例如 `"{\"code\":200}"`。
- 支持日志中缺少外层引号但仍保留内部转义的 JSON，例如 `{\"code\":200}`。
- JSON key、value、花括号使用不同语义颜色展示。
- 自动识别字符串形式的子 JSON，并使用黄色波浪线标记可展开的 value。
- 光标放在带波浪线的 value 上时，可通过 IDEA“显示意图动作”快捷键选择“将子 JSON 序列化”。
- 编辑器字体、字号和主题跟随 IDEA 全局编辑器设置。
- 左侧 gutter 显示行号和折叠标记，嵌套 Object 与 Array 可以分别展开或收起。
- 输入框右键菜单提供“格式化 JSON”“一键复制”和 `Minify JSON`。
- 输入框获得焦点时可按 `Ctrl+Z`，逐步撤回输入、格式化、压缩、子 JSON 展开或 `Alt+K` 写入操作。
- 编辑器上方提供 IDEA 原生风格的 A-Z、Z-A 小图标按钮；悬停可查看功能说明，Array 元素顺序保持不变。
- 工具窗不再显示顶部操作说明或底部状态提示，无效操作不会覆盖当前结果。

## 使用方式

### 调用运行中的 Java 或 Spring Boot 服务

1. 安装插件后，用 IDEA 的 **Application** 或 **Spring Boot** 配置重新 Run 或 Debug 本地 Spring Boot 2 或 3（Jackson 2）服务一次。应用就绪后，可直接调用静态方法，以及能唯一匹配 Spring Bean 的实例方法（包括 Controller、Service、Repository、Component 和 `@Bean` 注册的对象）。可从实现类、接口或父类的方法声明进入，普通实例与固定目标代理也支持 `private` 方法，无需断点或手动登记。普通 Java 应用也可使用下面的手动登记或 Debug 调用方式。
2. 在项目源码的方法声明或方法体上右键，选择 **在 Auto-JetTools 中调用 Java 方法**。插件优先匹配源码所在模块，并记住手选的运行配置。同一范围内只有一个进程或只有一个已就绪的调用通道时会自动选中，多个候选仍无法区分时可按 PID 选择。
3. 点击参数名切换编辑器。`add(int left, int right)` 可以在 `left` 填 `7`，在 `right` 填 `5`。字符串直接填原文，数组填 JSON 数组。对象页直接粘贴对象本身，例如 `generalEvent` 页填 `{"eventType":"Login","data":{"accountType":"WeCom_HD"}}`。零参数方法可直接调用。
4. 点击 **调用**。业务方法在服务进程中执行，结果区显示返回值或业务异常。网络等待上限为 30 秒，超时后业务方法可能继续执行。

#### 通过 IDEA Debug 调用

用 **Debug** 启动带 Jackson 2 `jackson-databind` 的本地 Java 应用。实例方法需要在声明类的实例方法里命中断点，并在 Debug 窗口选中该栈帧，插件会用该帧的 `this` 作为接收对象。静态方法可在能访问声明类的 Java 栈帧中执行。暂停后即可在 Auto-JetTools 调用页点击 **调用**，包括 `private` 方法。参数和返回值在目标 JVM 中由 Jackson 转换。

#### 接入目标应用

`runtime` 是一个 Java 8+ 本地开发组件（Spring Boot 3 应用本身需要 Java 17+）。运行 `gradlew :runtime:jar` 后可取得 `runtime/build/libs/auto-jettools-runtime-1.0.0.jar`。在本机 Maven 仓库安装它，或将该 JAR 加入目标应用的开发运行类路径。

```powershell
mvn install:install-file "-Dfile=runtime/build/libs/auto-jettools-runtime-1.0.0.jar" "-DgroupId=com.lazerox.jettools" "-DartifactId=auto-jettools-runtime" "-Dversion=1.0.0" "-Dpackaging=jar"
```

Maven 应用添加依赖 `com.lazerox.jettools:auto-jettools-runtime:1.0.0`，并提供 Jackson 2 的 `jackson-databind`。Spring Boot 项目可以在本地开发配置类中注入已有的 `ObjectMapper` 和业务 Bean。例如，`LoginService.handleEvent(GeneralEvent<LoginEvent> event)` 可以这样登记：

```java
/** 在 local 配置下开放登录事件示例，Spring 关闭时释放本地端口。 */
@Bean(destroyMethod = "close")
@Profile("local")
public LocalMethodServer jetTools(ObjectMapper mapper, LoginService service) throws Exception {
    // 注入容器返回的对象，事务等代理行为随业务 Bean 生效。
    return new LocalMethodServer(mapper)
            .register(LoginService.class, service, "handleEvent", GeneralEvent.class)
            .start();
}
```

以 `local` profile 启动上述服务。`LocalMethodServer` 位于 `com.lazerox.jettools` 包。静态方法的实例位置传 `null`。普通 Java 应用可在启动时使用相同的 `register(...).start()` 并在退出时调用 `close()`。每个 JVM 启动一个组件，登记需要测试的公开方法；重载按声明类、方法名和参数类型精确匹配。组件使用应用提供的 Jackson 配置和方法的泛型声明转换对象。IDE 与应用需要在同一用户下运行，插件通过 IDEA 启动的本地 Java 进程识别服务。

### 从代码或终端格式化

1. 在代码编辑器、运行控制台或终端中选中 JSON 文本。
2. 按下 `Alt+K`。
3. 插件会自动打开右侧“Auto-JetTools”工具窗并显示格式化结果。

如果快捷键与本地 Keymap 冲突，可以在 IDEA 的 `Settings | Keymap` 中搜索“格式化 JSON 到侧边栏”进行修改。

### 从代码或终端格式化 Proto

1. 在代码编辑器、运行控制台或终端中选中十六进制 Protobuf wire 数据。
2. 按下 `Alt+L`。
3. 插件会自动打开右侧工具窗，并按字段编号输出整数、字符串、嵌套消息或字节字段。

例如，选中 `08 96 01 12 03 66 6f 6f` 后会输出：

```text
[1](i):150
[2](s):foo
```

十六进制内容前后可以包一层英文双引号，例如 `"08 96 01 12 03 66 6f 6f"` 与上述输入等价。

如果快捷键与本地 Keymap 冲突，可以在 IDEA 的 `Settings | Keymap` 中搜索“格式化 Proto 到侧边栏”进行修改。

### 在工具窗中格式化

1. 打开右侧“Auto-JetTools”工具窗。
2. 在编辑区域粘贴或输入 JSON。
3. 在输入框中点击右键，选择“格式化 JSON”。
4. 需要复制完整结果时，在右键菜单中选择“一键复制”。

右键菜单中的 `Minify JSON` 可以移除缩进和换行，将当前内容转换为单行 JSON。

使用编辑器上方的 A-Z 或 Z-A 小图标按钮，可以递归排序每一层 Object 的同级 key。鼠标移到按钮上会显示对应方向说明；排序后的结果会自动格式化并写回输入框，Array 的元素位置不会被调整。需要恢复排序前内容时可按 `Ctrl+Z`。

点击工具窗顶部的“格式化 Proto”按钮，可以直接格式化输入框中的完整十六进制 Protobuf wire 数据。输出中的每个 `(pb)` 父字段都可以折叠，折叠后显示 `...x个`，其中 `x` 表示该父字段的直接子字段数量。

### 展开字符串子 JSON

当某个字符串 value 解码后是合法的 JSON Object 或 Array 时，插件会为整个 value 显示黄色波浪线。把光标放入该 value，按 IDEA 的“显示意图动作”快捷键（默认 `Alt+Enter`），再选择“将子 JSON 序列化”，该字符串就会转换为真正的嵌套结构，并自动重新格式化完整 JSON。

例如：

```json
{
  "data": {
    "content": "{\"code\":200,\"message\":\"success\"}"
  }
}
```

执行后：

```json
{
  "data": {
    "content": {
      "code": 200,
      "message": "success"
    }
  }
}
```

### 转义 JSON 示例

以下两种输入都可以格式化：

```text
"{\"code\":200,\"message\":\"success\",\"data\":{\"id\":1001,\"name\":\"Tony\",\"roles\":[\"admin\",\"user\"]}}"

{\"code\":200,\"message\":\"success\",\"data\":{\"id\":1001,\"name\":\"Tony\",\"roles\":[\"admin\",\"user\"]}}
```

输出：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "id": 1001,
    "name": "Tony",
    "roles": [
      "admin",
      "user"
    ]
  }
}
```

## Object 与集合折叠

格式化后的多行 Object 和 Array 会在编辑区域左侧显示折叠标记。Object 折叠后显示为 `{…}`，Array 会显示顶层元素数量，例如 5 个元素折叠后显示为 `[...,5个]`；再次点击即可恢复。嵌套结构或字符串中的逗号不会影响集合数量，字符串 value 中出现的 `{`、`}`、`[` 或 `]` 也不会被误识别为折叠范围。

## 开发环境

- JDK 21
- Gradle Wrapper 9.6.1
- Kotlin 2.3.20
- IntelliJ Platform Gradle Plugin 2.18.1
- 编译基准 IDE：IntelliJ IDEA 2025.3.5（Build `253.33514.17`）
- 发布兼容范围：IntelliJ IDEA 2025.3.5 至 2026.3.x（包含 2026.3 Build `263.7307.200`）

## 本地运行

Windows：

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
.\gradlew.bat runIde
```

macOS / Linux：

```bash
./gradlew runIde
```

## 构建插件

Windows：

```powershell
.\gradlew.bat buildPlugin
```

macOS / Linux：

```bash
./gradlew buildPlugin
```

构建产物位于 `build/distributions/`。

## 项目结构

```text
src/main/kotlin/
├── FormatCurrentProtoAction.kt  工具窗顶部 Proto 格式化按钮动作
├── FormatJsonAction.kt          Alt+K 动作与编辑器/终端选区读取
├── FormatProtoAction.kt         Alt+L 动作与 Proto 格式化结果写入
├── FormatCurrentJsonAction.kt   输入框右键格式化动作
├── CopyJsonAction.kt            输入框右键一键复制动作
├── JsonFormatter.kt             普通 JSON 与转义 JSON 解析、格式化
├── JsonToolWindowFactory.kt     右侧工具窗入口
├── JsonToolWindowService.kt     JSON 编辑器、语法配色、结构折叠与一键复制
├── MinifyJsonAction.kt          结果框右键单行压缩动作
├── MyMessageBundle.kt           国际化消息读取
├── ProtoFormatter.kt            无 schema 的 Protobuf wire 数据解析与格式化
└── SelectedTextReader.kt        JSON、Proto 快捷键共用的选区读取

src/main/resources/
├── META-INF/plugin.xml          插件、工具窗和快捷键注册
├── META-INF/pluginIcon*.png     插件 Logo
├── icons/autoJetTools*.svg     工具窗 Logo
└── messages/                    界面文本
```

## 主要配置

- Gradle Group：`com.LazeroX`
- 插件 ID：`com.LazeroX.Auto-Formatter`
- 插件名称：`Auto-JetTools`
- 工具窗 ID：`AutoFormatter`
- 默认快捷键：JSON `Alt+K`，Proto `Alt+L`
