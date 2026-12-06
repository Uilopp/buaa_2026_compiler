# BUAA 2026 Compiler

Java 17 实现的 SysY 编译器：前端完成词法、语法和语义分析，中端生成并优化 LLVM 风格 IR，后端生成 MIPS 汇编。仅使用 JDK，无第三方依赖。

## 目录

- `frontend/`：词法分析、递归下降语法分析、语义检查。
- `ir/`：IR 数据结构、生成、打印与校验。
- `opt/`：IR/MIPS 优化 Pass、管线与开关。
- `backend/mips/`：Phi 降低、栈帧分配、指令选择与运行时系统调用。
- `Compiler.java`：编译入口；`config.json`：评测配置。

## 构建与运行

在源码根目录执行（Bash/Git Bash）：

```bash
javac -encoding UTF-8 -d build/classes Compiler.java \
  frontend/*/*.java ir/*.java ir/model/*.java backend/mips/*.java \
  opt/*.java opt/ir/*.java opt/ir/support/*.java opt/mips/*.java opt/mips/model/*.java
```

在待编译程序所在目录放置 `testfile.txt`，然后运行：

```bash
java -cp <源码根目录>/build/classes Compiler
```

存在前端错误时输出 `error.txt`；正确程序输出 `llvm_ir.txt` 和 `mips.txt`。编译器不读取标准输入，MIPS 输入输出由生成程序通过 MARS syscall 完成。

## 优化与结构

优化开关集中在 `opt/OptConfig.java`，执行顺序由 `opt/OptPipeline.java` 管理。当前包括 Mem2Reg、GVN、LICM、内联、强度削减、窥孔优化和寄存器分配。

MIPS 采用 `MipsModule / MipsFunction / MipsBasicBlock / MipsInstruction` 结构。后端文本在优化入口只解析一次，各 Pass 直接传递模块对象，结束后统一打印。IR 传播与 GVN 分别设置 8、4 轮预算，空 Pass 分组直接跳过；后续重点是收敛循环旋转的重复 CFG 扫描。
