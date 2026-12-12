package sysy.common;

/**
 * 一条编译错误：行号 + 类别码。
 *
 * <p>词法、语法、语义三个阶段共用这一个记录类型，统一由 {@link Diagnostics} 收集和输出。
 */
public class CompileError {

    private final int lineNum;
    private final ErrorCode code;

    public CompileError(int lineNum, ErrorCode code) {
        this.lineNum = lineNum;
        this.code = code;
    }

    public int getLineNum() {
        return lineNum;
    }

    public ErrorCode getCode() {
        return code;
    }

    /** error.txt 里的一行，如 "5 i"。 */
    @Override
    public String toString() {
        return lineNum + " " + code.code();
    }
}
