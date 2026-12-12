import sysy.codegen.LlvmEmitter;
import sysy.codegen.MipsEmitter;
import sysy.common.CompileError;
import sysy.common.Diagnostics;
import sysy.ir.IrBuilder;
import sysy.ir.IrModule;
import sysy.ir.IrVerifier;
import sysy.lexer.Lexer;
import sysy.lexer.Token;
import sysy.opt.Optimizer;
import sysy.parser.ASTNode;
import sysy.parser.Parser;
import sysy.semantic.SemanticAnalyzer;
import sysy.semantic.Symbol;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 编译器入口。
 *
 * <p>本类放在工程第一层且不声明包：平台要求主类在最外层、全部源码同处默认包
 * （tools/make_submission.py 拍平时会把 sysy/ 下的包名去掉），其它类仍按包分目录。
 *
 * <p>流程：读入 testfile.txt → 词法分析 → 语法分析 → 语义分析 → 中间代码 → 目标代码。
 * 三个阶段都会把错误报给同一个 {@link Diagnostics}：只要检查出错误就写 error.txt
 * （每行"行号 类别码"），不再生成目标代码；否则写 symbol.txt、llvm_ir.txt 和 mips.txt。
 *
 * <p>中间代码选择 LLVM IR（见 {@link IrBuilder}/{@link LlvmEmitter}），MIPS 由同一份内存 IR
 * 降低得到（{@link MipsEmitter}），不回头解析 LLVM 文本。
 *
 * <p>命令行参数（都可省略，平台评测不传参数）：
 * <ul>
 *   <li>{@code --input <文件>} / {@code -i <文件>}：指定输入文件，默认 testfile.txt；</li>
 *   <li>{@code --verbose} / {@code -v}：打印写出的文件摘要；</li>
 *   <li>{@code --opt} / {@code -O1} / {@code -O2}：开启优化，{@code -O0} 关闭（默认）。</li>
 * </ul>
 */
public class Compiler {

    private static final String INPUT_FILE  = "testfile.txt";
    private static final String ERROR_FILE  = "error.txt";
    private static final String SYMBOL_FILE = "symbol.txt";
    private static final String LLVM_FILE   = "llvm_ir.txt";
    private static final String MIPS_FILE   = "mips.txt";

    public static void main(String[] args) {
        String inputPath = INPUT_FILE;
        boolean verbose = false;
        int optLevel = 0;
        for (int i = 0; i < args.length; i++) {
            if (("--input".equals(args[i]) || "-i".equals(args[i])) && i + 1 < args.length) {
                inputPath = args[++i];
            } else if ("--verbose".equals(args[i]) || "-v".equals(args[i])) {
                verbose = true;
            } else if ("--opt".equals(args[i]) || "-O1".equals(args[i]) || "-O".equals(args[i])) {
                optLevel = 1;
            } else if ("-O2".equals(args[i])) {
                optLevel = 2;
            } else if ("-O0".equals(args[i])) {
                optLevel = 0;
            }
        }

        String source;
        try {
            source = readSource(inputPath);
        } catch (IOException e) {
            // 运行时输出保持纯 ASCII：Java 8 在 Windows 上按本地代码页输出中文，
            // 在 UTF-8 的控制台里会花屏（注释用中文不受影响）
            System.err.println("cannot read " + inputPath + ": " + e.getMessage());
            return;
        }

        // ==================== 前端三个阶段 ====================
        Diagnostics diagnostics = new Diagnostics();

        // 1. 词法分析：源程序 → 记号序列
        List<Token> tokens = new Lexer(source, diagnostics).tokenize();

        // 2. 语法分析：记号序列 → 语法树（即使词法有错也继续，保证一次报全）
        ASTNode compUnit = new Parser(tokens, diagnostics).parseCompUnit();

        // 3. 语义分析：符号表登记 + 语义检查（同样继续收集）
        SemanticAnalyzer sema = new SemanticAnalyzer(diagnostics);
        sema.analyze(compUnit);

        // ==================== 中端 / 后端 ====================
        // 文法说明：有错误的源程序完成语义分析后不再进行中间代码生成。
        // 无错误时：AST → 内存 IR →（可选优化）→ LLVM IR 文本 + MIPS 汇编。
        String llvmText = null;
        String mipsText = null;
        if (!diagnostics.hasErrors()) {
            try {
                IrModule ir = new IrBuilder(compUnit).build();
                Optimizer.optimize(ir, optLevel);
                IrVerifier.verify(ir);          // 自检：类型/控制流不变量
                llvmText = new LlvmEmitter().emit(ir);
                mipsText = new MipsEmitter().emit(ir);
            } catch (RuntimeException e) {
                // 中端内部错误：两个目标文件都不输出（宁可评测失败，也不生成半成品）
                llvmText = null;
                mipsText = null;
                System.err.println("code generation failed: " + e);
                e.printStackTrace();
            }
        }

        // ==================== 输出 ====================
        // 先清掉上次运行留下的旧结果，避免连跑多个样例时读到过期文件
        new File(ERROR_FILE).delete();
        new File(SYMBOL_FILE).delete();
        new File(LLVM_FILE).delete();
        new File(MIPS_FILE).delete();

        if (diagnostics.hasErrors()) {
            writeErrorFile(diagnostics.merged(), verbose);
        } else {
            writeSymbolFile(sema.getSymtab().getSortedSymbols(), verbose);
            if (llvmText != null) writeTextFile(LLVM_FILE, llvmText, verbose);
            if (mipsText != null) writeTextFile(MIPS_FILE, mipsText, verbose);
        }
    }

    // ==================== 输入输出 ====================

    private static String readSource(String path) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append("\n");
            }
        }
        return sb.toString();
    }

    /** 输出文本（UTF-8 无 BOM，'\n' 换行）。 */
    private static void writeTextFile(String path, String content, boolean verbose) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(path), StandardCharsets.UTF_8)) {
            w.write(content);
        } catch (IOException e) {
            e.printStackTrace();
            return;
        }
        if (verbose) {
            int lines = 1;
            for (int i = 0; i < content.length(); i++) {
                if (content.charAt(i) == '\n') lines++;
            }
            System.out.println("=== " + path + " (" + lines + " lines) ===");
        }
    }

    /** 输出错误：每行"行号 类别码"。 */
    private static void writeErrorFile(List<CompileError> errors, boolean verbose) {
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(ERROR_FILE))) {
            for (CompileError e : errors) {
                bw.write(e.toString());
                bw.newLine();
            }
        } catch (IOException e) {
            e.printStackTrace();
            return;
        }
        if (verbose) {
            System.out.println("=== " + ERROR_FILE + " (" + errors.size() + " errors) ===");
            for (CompileError e : errors) {
                System.out.println(e);
            }
        }
    }

    /** 输出符号表：每行"作用域编号 名字 类型"。 */
    private static void writeSymbolFile(List<Symbol> symbols, boolean verbose) {
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(SYMBOL_FILE))) {
            for (Symbol s : symbols) {
                bw.write(s.scopeId + " " + s.name + " " + s.typeName());
                bw.newLine();
            }
        } catch (IOException e) {
            e.printStackTrace();
            return;
        }
        if (verbose) {
            System.out.println("=== " + SYMBOL_FILE + " (" + symbols.size() + " symbols) ===");
            for (Symbol s : symbols) {
                System.out.println(s.scopeId + " " + s.name + " " + s.typeName());
            }
        }
    }
}
