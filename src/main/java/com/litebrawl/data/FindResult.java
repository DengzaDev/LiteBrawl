package com.litebrawl.data;

/**
 * 一次"按 UUID 查档案"的三种结果。
 *
 * <p>{@code Optional<Profile>} 把「库里没有这行」和「读库失败」压成同一个 {@code empty}，
 * 而调用方必须对这两种情况做**相反**的处理：前者可以认为"当前全 0 就是正确值"并允许写库，
 * 后者必须保持未载入、禁止写库。数据库抖一下就把玩家余额清零，正是压缩这两种语义的直接后果（N1）。</p>
 */
public sealed interface FindResult {

    /** 库里确实有这行，档案已灌满。 */
    record Found(Profile profile) implements FindResult {
    }

    /** 连接正常、语句正常执行，但没有这一行（新玩家）。 */
    record Missing() implements FindResult {
    }

    /** 读取失败（连不上、超时、表损坏……）：**不能**当成新玩家。 */
    record Failed(String reason, Throwable cause) implements FindResult {
    }

    static FindResult found(Profile profile) {
        return new Found(profile);
    }

    static FindResult missing() {
        return new Missing();
    }

    static FindResult failed(String reason, Throwable cause) {
        return new Failed(reason, cause);
    }
}
