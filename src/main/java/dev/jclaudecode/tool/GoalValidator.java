package dev.jclaudecode.tool;

/**
 * Goal 验证器(notes/328,学自 soloncode-ref GoalValidator):模型声明 complete 只是"申请",
 * 是否真达成由外部客观校验裁决——失败则退回 PURSUING 继续执行,自证完成不可信。
 */
@FunctionalInterface
public interface GoalValidator {

    /**
     * 验证目标是否真实完成。
     *
     * @param condition 目标条件(如 "all tests pass")
     * @return 验证结果(不可变值对象)
     */
    ValidationResult validate(String condition);

    /** 验证结果。 */
    record ValidationResult(boolean passed, String detail) {

        public static ValidationResult pass() {
            return new ValidationResult(true, "");
        }

        public static ValidationResult fail(String detail) {
            return new ValidationResult(false, detail);
        }
    }

    /** 恒通过(参照 NoopValidator):无客观校验手段的目标(如"调研完毕")由模型自证。 */
    static GoalValidator noop() {
        return condition -> ValidationResult.pass();
    }
}
