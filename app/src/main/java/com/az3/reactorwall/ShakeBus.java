package com.az3.reactorwall;

/** 摇晃联动的计数：壁纸进程里加一，控制台读出来显示，用来判断传感器到底有没有触发。 */
final class ShakeBus {
    static volatile int hits = 0;
    static volatile long lastMs = 0L;
}
