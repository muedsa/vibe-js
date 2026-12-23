package com.muedsa.js.ast

import com.muedsa.js.lexer.SourceRange
import com.muedsa.js.runtime.value.JSArray
import com.muedsa.js.runtime.value.PropertyKey

/** 标识符（变量名）。 */
class Identifier(
    val name: String,
    override val range: SourceRange,
) : Expression() {

    /**
     * 解释器解析缓存：相对当前词法环境的父级层数与声明式环境槽位。
     *
     * 仅保存数字提示，避免长寿命的函数体或预解析程序留住某次调用的整个环境。
     * -1 表示尚未解析；每次都从本次调用的环境取绑定，并校验遮蔽和槽位名。
     */
    internal var slotDepth: Int = -1
    internal var slotIndex: Int = -1

    // 预解析程序可比引擎活得更久。按需复用源码确定的键，不在节点上保存全局对象或描述符。
    private var cachedKey: PropertyKey.Str? = null
    internal val globalKey: PropertyKey.Str
        get() = cachedKey ?: PropertyKey.Str(name).also { cachedKey = it }
}

/** 数字字面量。 */
class NumberLiteral(
    val value: Double,
    override val range: SourceRange,
) : Expression()

/**
 * BigInt 字面量（如 `2n`）。
 *
 * 运行时解析为 [com.muedsa.js.runtime.value.JSBigInt]；数字分隔符 `_` 在解析时移除。
 */
class BigIntLiteral(
    val raw: String,
    override val range: SourceRange,
) : Expression()

/** 正则字面量。 */
class RegExpLiteral(
    val pattern: String,
    val flags: String,
    override val range: SourceRange,
) : Expression()

/**
 * 模板字符串。
 *
 * @property quasis 文本段（长度 = expressions.size + 1）
 * @property rawQuasis 文本段的原始源码（保留转义形式，供标签模板使用）
 * @property expressions `${...}` 中的表达式
 */
class TemplateLiteral(
    /** cooked 文本段；null 表示含非法转义（普通模板在解析期拒绝，标签模板传入 undefined） */
    val quasis: List<String?>,
    val rawQuasis: List<String>,
    val expressions: List<Expression>,
    override val range: SourceRange,
) : Expression()

/** 字符串字面量（已解码）。 */
class StringLiteral(
    val value: String,
    override val range: SourceRange,
    /** 源码中是否包含转义（指令序言要求源码字面形式一致）。 */
    val containsEscape: Boolean = false,
) : Expression()

/** 布尔字面量。 */
class BooleanLiteral(
    val value: Boolean,
    override val range: SourceRange,
) : Expression()

/** null 字面量。 */
class NullLiteral(
    override val range: SourceRange,
) : Expression()

/** this 表达式。 */
class ThisExpr(
    override val range: SourceRange,
) : Expression()

/** 展开元素 `...expr`（数组字面量、调用参数、解构 rest）。 */
class SpreadElement(
    val argument: Expression,
    override val range: SourceRange,
) : Expression()

/**
 * 数组字面量。
 *
 * elements 中的 null 表示数组空洞（hole），SpreadElement 表示展开。
 */
class ArrayLiteral(
    val elements: List<Expression?>,
    override val range: SourceRange,
    /** 解构模式校验需要知道 rest 后是否出现尾逗号（表达式数组允许）。 */
    val restFollowedByComma: Boolean = false,
) : Expression()

/** 对象字面量属性的种类。 */
enum class PropertyKind {
    INIT,
    GET,
    SET,
}

/** 对象字面量元素基类。 */
sealed class ObjectLiteralElement : ASTNode()

/**
 * 对象字面量的一个属性。
 *
 * 支持：
 * - `key: value`（kind = INIT）
 * - 简写 `{ a }` / `{ a = 1 }`（后者用于解构默认值）
 * - 方法 `{ f() {} }`（value 为 FunctionExpression）
 * - getter/setter `{ get x() {} }` / `{ set x(v) {} }`
 * - 计算键 `{ [expr]: value }`（computed = true）
 */
class ObjectProperty(
    val key: Expression,
    val kind: PropertyKind,
    val value: Expression,
    val computed: Boolean,
    override val range: SourceRange,
    /** 是否为方法语法（含访问器），方法不是构造器且没有 prototype */
    val method: Boolean = false,
) : ObjectLiteralElement()

/** 对象展开属性 `...expr`。 */
class ObjectSpreadProperty(
    val argument: Expression,
    override val range: SourceRange,
) : ObjectLiteralElement()

/** 对象字面量。属性保持源码顺序。 */
class ObjectLiteral(
    val properties: List<ObjectLiteralElement>,
    override val range: SourceRange,
    /** 剩余元素后出现逗号；对象字面量合法，对象模式为早期错误 */
    val restFollowedByComma: Boolean = false,
) : Expression()

/**
 * 函数表达式，例如 `function (a) { ... }`。
 *
 * @property name 可选函数名（命名函数表达式）
 * @property strict 函数体是否为严格模式
 * @property varDeclarations 函数体内需要提升的 var
 * @property functionDeclarations 函数体内需要提升的函数声明
 */
class FunctionExpression(
    val name: String?,
    val params: List<Parameter>,
    val body: BlockStatement,
    val strict: Boolean,
    val isAsync: Boolean,
    /** 是否为同步生成器函数（`function* f() {}`）。 */
    val isGenerator: Boolean = false,
    val varDeclarations: List<String>,
    val functionDeclarations: List<FunctionDeclaration>,
    override val range: SourceRange,
    /** 对象/类方法语法：名字仅用于 SetFunctionName，不建立词法名字绑定 */
    val isMethodDefinition: Boolean = false,
    /** class 字段初始化表达式（仅 FIELD 成员使用；null 表示初始化为 undefined） */
    val fieldInitializer: Expression? = null,
    /** 源码文本（Function.prototype.toString 使用；null 表示不可用） */
    val sourceText: String? = null,
    /** 函数体是否引用 arguments（Parser 预计算；含箭头函数内的引用） */
    internal val usesArguments: Boolean = false,
    /** 函数体是否包含直接 eval（Parser 预计算；保守标记 eval 标识符引用） */
    internal val containsDirectEval: Boolean = false,
) : Expression()

/**
 * 箭头函数。
 *
 * body 与 expressionBody 恰有一个非空。
 */
class ArrowFunction(
    val params: List<Parameter>,
    val body: BlockStatement?,
    val expressionBody: Expression?,
    val strict: Boolean,
    val isAsync: Boolean,
    val varDeclarations: List<String>,
    val functionDeclarations: List<FunctionDeclaration>,
    override val range: SourceRange,
    /** 箭头函数体所处的 new.target 语法上下文 */
    val allowsNewTarget: Boolean = false,
    /** 源码文本（Function.prototype.toString 使用） */
    val sourceText: String? = null,
) : Expression()

/**
 * `yield` / `yield*` 表达式（只允许出现在生成器函数体内）。
 *
 * - `yield` 没有实参时 argument 为 null，产出 undefined；
 * - `yield* expr` 的 delegate 为 true，按迭代协议转发整个迭代器。
 */
class YieldExpression(
    /** 被产出（或委托）的表达式；`yield` 后直接换行/结束时为 null。 */
    val argument: Expression?,
    /** 是否为 `yield*` 委托形式。 */
    val delegate: Boolean,
    override val range: SourceRange,
) : Expression()

/** 成员访问，例如 `obj.prop` 或 `obj[key]`。 */
class MemberExpr(
    val obj: Expression,
    val property: Expression,
    val computed: Boolean,
    override val range: SourceRange,
) : Expression() {

    // 只复用源码确定的字符串键，避免长寿命的 AST 留住上次访问的对象或属性值。
    private var cachedKey: PropertyKey.Str? = null

    internal val staticKey: PropertyKey.Str?
        get() {
            if (computed || property !is Identifier) return null
            return cachedKey ?: PropertyKey.Str(property.name).also { cachedKey = it }
        }
}

/** 函数调用。 */
class CallExpr(
    val callee: Expression,
    val arguments: List<Expression>,
    override val range: SourceRange,
) : Expression()

/** new 表达式。 */
class NewExpr(
    val constructor: Expression,
    val arguments: List<Expression>,
    override val range: SourceRange,
) : Expression()

/** 可选链中的一个后续操作（成员访问或调用）。 */
sealed class OptionalChainOperation

/** 可选链成员访问；optional 表示该段前有 `?.`。 */
class OptionalChainMember(
    val property: Expression,
    val computed: Boolean,
    val optional: Boolean,
) : OptionalChainOperation()

/** 可选链调用；optional 表示 `?.(...)`。 */
class OptionalChainCall(
    val arguments: List<Expression>,
    val optional: Boolean,
) : OptionalChainOperation()

/**
 * 可选链表达式 `a?.b[c]?.(d)`。
 *
 * 整条链在任一 optional 段遇到 null/undefined 时短路，后续成员/参数不再求值。
 */
class OptionalChainExpr(
    val base: Expression,
    val operations: List<OptionalChainOperation>,
    override val range: SourceRange,
) : Expression()

/**
 * 赋值表达式（包括复合赋值）。
 *
 * @property target 赋值目标（Identifier 或 MemberExpr）
 * @property operator 赋值运算符，例如 "="、"+="
 */
class AssignmentExpr(
    val target: Expression,
    val operator: String,
    val value: Expression,
    override val range: SourceRange,
    /** 目标在源码中被括号包裹（如 `(fn) = ...`），不参与 NamedEvaluation */
    val lhsParenthesized: Boolean = false,
) : Expression()

/**
 * 自增/自减表达式。
 *
 * @property target 操作目标（Identifier 或 MemberExpr）
 * @property operator "++" 或 "--"
 * @property prefix 是否为前缀形式
 */
class UpdateExpr(
    val target: Expression,
    val operator: String,
    val prefix: Boolean,
    override val range: SourceRange,
) : Expression()

/** 一元运算表达式。 */
class UnaryOp(
    val operator: String,
    val operand: Expression,
    override val range: SourceRange,
) : Expression()

/** 二元运算表达式。 */
class BinaryOp(
    val left: Expression,
    val operator: String,
    val right: Expression,
    override val range: SourceRange,
) : Expression()

/** 三元条件表达式。 */
class ConditionalExpr(
    val condition: Expression,
    val thenBranch: Expression,
    val elseBranch: Expression,
    override val range: SourceRange,
) : Expression()

/** class 表达式。 */
class ClassExpression(
    val name: String?,
    val superClass: Expression?,
    val members: List<ClassMember>,
    override val range: SourceRange,
    /** 源码文本（class 构造器的 Function.prototype.toString 使用） */
    val sourceText: String? = null,
) : Expression()

/** super 引用（用于 super() 与 super.method）。 */
class SuperExpr(
    override val range: SourceRange,
) : Expression()

/**
 * 私有名引用 `#name`。
 *
 * 仅作为成员访问的属性（obj.#x）或 `#x in obj` 的左操作数出现；
 * 其余位置由 Parser 报早期错误。
 */
class PrivateIdentifier(
    val name: String,
    override val range: SourceRange,
) : Expression()

/** 私有名品牌检查 `#name in obj`。 */
class PrivateInExpr(
    val name: String,
    val objectExpression: Expression,
    override val range: SourceRange,
) : Expression()

/** new.target 元属性。 */
class NewTargetExpr(
    override val range: SourceRange,
) : Expression()

/** 仅用于身份比较，不反向引用引擎。 */
internal class TemplateRealm

/** 标签模板：tag`...${expr}...`。 */
class TaggedTemplate(
    val tag: Expression,
    /** cooked 文本段；null 表示该段 cooked=undefined（非法转义） */
    val quasis: List<String?>,
    val rawQuasis: List<String>,
    val expressions: List<Expression>,
    override val range: SourceRange,
) : Expression() {
    // 仅引擎内部解析的代码允许就地保存模板，站点随函数体或一次性脚本一起释放。
    internal var templateRealm: TemplateRealm? = null
    internal var localTemplate: JSArray? = null

    // 宿主可重复使用的 AST 只记下标提示，不能通过数组原型反向留住某个引擎。
    internal var templateIndex: Int = -1

    // 宿主也能提取内部函数体交给其他引擎。此时用独立键，避免对方通过节点留住原引擎。
    private var foreignKey: Any? = null

    internal fun sharedTemplateKey(): Any {
        if (templateRealm == null) return this
        return foreignKey ?: Any().also { foreignKey = it }
    }
}

/** 空值合并表达式 `??`。 */
class CoalesceExpr(
    val left: Expression,
    val right: Expression,
    override val range: SourceRange,
) : Expression()

/** 逗号表达式。 */
class SequenceExpr(
    val expressions: List<Expression>,
    override val range: SourceRange,
) : Expression()
