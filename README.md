# Research Radar 科研雷达

这是一个用于学习实证软件工程工具开发的 Java 项目。V0.0.1 回答一个小问题：如何用程序表示一份科研数据集，并让使用者读到它的信息？运行后，终端会展示一条明确标记的模拟记录。所有值都来自源码，运行过程离线。

## 第一次运行

需要 JDK 21（含编译器 `javac` 和运行器 `java`）。以下命令适用于本机的 macOS 和 zsh，请在同一个终端窗口依次执行。

**1. 进入项目并选择 JDK。** 本机 IntelliJ IDEA 自带的 JDK 是 21.0.7。下面的命令在当前终端及其子进程中选用它，并显示实际版本。若在其他机器上操作，可将 `JAVA_HOME` 改为那台机器的 JDK 21 路径。

```sh
cd "$HOME/Desktop/Research Radar"
export JAVA_HOME="/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
java -version
javac -version
```

**2. 编译并运行主程序。** 编译成功时 `javac` 通常没有输出。

```sh
mkdir -p out/main out/test
javac --release 21 -encoding UTF-8 -d out/main \
  src/main/java/researchradar/model/Dataset.java \
  src/main/java/researchradar/Main.java
java -cp out/main researchradar.Main
```

终端应显示：

```text
Research Radar V0.0.1 | 模拟数据
ID：DEMO-001
标题：代码审查评论样本
描述：用于演示的虚构记录，描述一次代码审查中的评论。
数据来源：本地模拟目录
发布日期：2026-12-01
数据集链接：https://example.org/datasets/demo-001
```

**3. 编译并运行测试。** 先完成第 2 步，让测试编译器能在 `out/main` 找到被测类。

```sh
javac --release 21 -encoding UTF-8 -cp out/main -d out/test \
  src/test/java/researchradar/model/DatasetTest.java \
  src/test/java/researchradar/MainTest.java
java -cp out/main:out/test researchradar.model.DatasetTest
java -cp out/main:out/test researchradar.MainTest
```

成功时会分别看到 `DatasetTest 通过（字段读取、边界值、缺失值）` 和 `MainTest 通过（六项信息的逐行展示）`。断言失败时会显示错误位置，测试进程以非零状态退出。测试使用显式检查，无需添加 `-ea`。

## 从哪里读起

| 文件或目录 | 用途 |
| --- | --- |
| [Main.java](src/main/java/researchradar/Main.java) | 从 `main` 读起，看一条记录如何创建并打印 |
| [Dataset.java](src/main/java/researchradar/model/Dataset.java) | 六个字段、构造规则和读取方法 |
| [DatasetTest.java](src/test/java/researchradar/model/DatasetTest.java) | 检查正常记录、边界输入与构造异常 |
| [MainTest.java](src/test/java/researchradar/MainTest.java) | 用另一条模拟记录核对展示文字 |
| [学习笔记](docs/learning-notes.md) | 逐段读代码，理解命令，动手修改一次样例 |
| [架构说明](docs/architecture.md) | 类的职责、依赖方向及设计取舍 |
| [V0.0.1 开发审阅报告](docs/reports/V0.0.1.md) | 本轮需求、完整 Java 源码、复测记录和审阅问题，可单文件转交 |
| [协作约定](AGENTS.md) · [版本记录](CHANGELOG.md) | 长期规范与各版交付范围 |
| `out/` | 本地编译产物，由上述命令生成，Git 忽略 |

想看到自己的修改，先在 `Main.main` 中把标题“代码审查评论样本”改成“构建日志样本”，保留模拟声明，再执行第 2、3 步。当前程序一次展示一条固定记录；运行结束后对象随进程释放。
