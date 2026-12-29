package dev.agentphone.app

import android.app.Application

/** 启动时不创建 Node、MCP、引擎或常驻服务，也不扫描宿主包。 */
class AgentPhoneApplication : Application()
