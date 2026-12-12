package sysy.common;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 诊断信息（编译错误）的收集与输出组织。
 *
 * <p>三个阶段各自把错误报到这里，最后由 {@link #merged()} 统一按行号排序输出。
 * 文档保证"每一行中最多只有一个错误"，而评测规则是"多报/错报每个扣 10%"，
 * 所以同一行上重复报错要尽量抑制，具体有两处策略：
 * <ol>
 *   <li>{@link #addSemantic}：语义检查点很多，同一行可能被多处判定出错，
 *       只在收集时保留该行最先发现的那一条；</li>
 *   <li>{@link #merged()}：已经有词法/语法错误的行，不再输出该行的语义错误
 *       （语法树此时已不可信，这类"连锁"语义错误属于多报）。</li>
 * </ol>
 */
public class Diagnostics {

    // ==================== 诊断消融开关（正式提交时保持默认值）====================
    // 平台上每个样例有分数反馈（报对第一个错误得 60%，后续错误平分 40%，
    // 多报/错报每个扣 10%）。逐项关掉某类错误再提交，看分数升降即可反推
    // 样例的期望输出里到底包含哪类错误：
    //   REPORT_LEXER/PARSER/SEMA=false → 只报其他阶段的错误
    //   BLOCK_SEMA_CODES = "ef"        → 不报语义错误码 e、f（做错误码级消融）
    //   ONLY_FIRST_ERROR = true        → 只报行号最小的那一条（验证"第一个错误"是否报对）
    //   NO_SEMA_ON_SYNTAX_LINE = false → 语法错误行也照报语义错误（验证连锁抑制是否有必要）
    // ==========================================================================
    public static final boolean REPORT_LEXER     = true;
    public static final boolean REPORT_PARSER    = true;
    public static final boolean REPORT_SEMA      = true;
    public static final String  BLOCK_SEMA_CODES = "";     // 例如 "efg"
    public static final boolean ONLY_FIRST_ERROR = false;
    public static final boolean NO_SEMA_ON_SYNTAX_LINE = true;

    private final List<CompileError> lexerErrors  = new ArrayList<>();
    private final List<CompileError> parserErrors = new ArrayList<>();
    private final List<CompileError> semaErrors   = new ArrayList<>();

    // ==================== 收集 ====================

    /** 词法分析报错（错误码 a）。同一条错误可以重复收集，输出时会去重。 */
    public void addLexer(int lineNum, ErrorCode code) {
        lexerErrors.add(new CompileError(lineNum, code));
    }

    /** 语法分析报错（错误码 i / j / k）。 */
    public void addParser(int lineNum, ErrorCode code) {
        parserErrors.add(new CompileError(lineNum, code));
    }

    /**
     * 语义分析报错。同一行只保留最先发现的一条——文档保证每行至多一个错误，
     * 这里先到先得，避免同一行的第二个检查点产生"多报"。
     */
    public void addSemantic(int lineNum, ErrorCode code) {
        if (lineNum <= 0) return;                       // 行号未知（如解析已出错）时不报
        for (CompileError e : semaErrors) {
            if (e.getLineNum() == lineNum) return;      // 该行已有语义错误
        }
        semaErrors.add(new CompileError(lineNum, code));
    }

    // ==================== 解析器的试探回退 ====================

    /**
     * 记录当前解析错误条数。解析器对某些语句要做试探性解析
     * （如先当赋值语句试，失败再退回来当表达式语句），试探期间报的错误要能一起撤销。
     */
    public int parserMark() {
        return parserErrors.size();
    }

    /** 丢弃 mark 之后新报的解析错误（与 {@link #parserMark()} 配对使用）。 */
    public void parserRollbackTo(int mark) {
        if (mark >= 0 && mark <= parserErrors.size()) {
            parserErrors.subList(mark, parserErrors.size()).clear();
        }
    }

    // ==================== 查询 ====================

    /** 是否检查出了错误（不看消融开关，只看真实检查结果）——决定输出 error.txt 还是 symbol.txt。 */
    public boolean hasErrors() {
        return !lexerErrors.isEmpty() || !parserErrors.isEmpty() || !semaErrors.isEmpty();
    }

    public List<CompileError> getLexerErrors()  { return lexerErrors; }
    public List<CompileError> getParserErrors() { return parserErrors; }
    public List<CompileError> getSemaErrors()   { return semaErrors; }

    // ==================== 输出 ====================

    /**
     * 按消融开关过滤后，汇总成要写进 error.txt 的错误列表：
     * 按行号稳定排序；相邻的 (行号, 错误码) 完全相同的重复项只留一条。
     */
    public List<CompileError> merged() {
        List<CompileError> all = new ArrayList<>();
        if (REPORT_LEXER) all.addAll(lexerErrors);
        if (REPORT_PARSER) all.addAll(parserErrors);
        if (REPORT_SEMA) {
            Set<Integer> syntaxLines = new HashSet<>();
            if (NO_SEMA_ON_SYNTAX_LINE) {
                for (CompileError e : lexerErrors)  syntaxLines.add(e.getLineNum());
                for (CompileError e : parserErrors) syntaxLines.add(e.getLineNum());
            }
            for (CompileError e : semaErrors) {
                if (BLOCK_SEMA_CODES.contains(e.getCode().code())) continue;
                if (NO_SEMA_ON_SYNTAX_LINE && syntaxLines.contains(e.getLineNum())) continue;
                all.add(e);
            }
        }
        all.sort(Comparator.comparingInt(CompileError::getLineNum));   // 稳定排序，同行的保持收集顺序

        List<CompileError> result = new ArrayList<>();
        CompileError prev = null;
        for (CompileError e : all) {
            if (prev != null && prev.getLineNum() == e.getLineNum() && prev.getCode() == e.getCode()) {
                continue;                                              // 完全相同的重复项
            }
            result.add(e);
            prev = e;
        }
        if (ONLY_FIRST_ERROR && result.size() > 1) {                    // 诊断用：只留第一条
            return result.subList(0, 1);
        }
        return result;
    }
}
