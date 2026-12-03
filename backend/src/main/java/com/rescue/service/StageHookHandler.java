package com.rescue.service;

/**
 * 任务走到某一步（签收 / 到达 / 开始 / 完成）后要跑的一类动作，按 {@link #kind()} 区分。
 * 钩子在库里只存 kind + payload（字符串），后端重启后照样能找到处理者接着跑——所以不能是闭包。
 * 实现类在构造时调 {@link TaskService#registerHookHandler} 登记自己。
 */
public interface StageHookHandler {

    String kind();

    /** 执行一次，返回一句结果说明（进度卡上显示）；失败也尽量回说明，抛异常会被记成「失败：…」 */
    String run(String payload);
}
