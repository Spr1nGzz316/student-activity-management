// 兼容旧命令。现在从活动行进入本场景；旧全局演示接口已停用。
process.env.ACTIVITY_DEMO_SCENARIO = 'seat'
await import('./test-activity-demos.mjs')
