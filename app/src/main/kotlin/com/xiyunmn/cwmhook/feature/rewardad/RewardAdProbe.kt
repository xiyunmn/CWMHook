package com.xiyunmn.cwmhook.feature.rewardad

import android.app.Activity
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import io.github.libxposed.api.XposedModule
import java.io.File
import java.lang.reflect.Method
import org.json.JSONObject

/** 任务页只记录固定的阶段名，避免读取请求参数、用户资产和响应内容。 */
internal object RewardAdProbe {
    private const val TAG = "CWMHook.RewardAdProbe"
    private const val FAKE_WEEK_EXP_MARKER = "/data/local/tmp/cwmhook_fake_week_exp"

    @Volatile
    private var enabled = false
    @Volatile
    private var createAdProbed = false
    @Volatile
    private var weekboxProbed = false
    @Volatile
    private var allMissionProbed = false
    @Volatile
    private var missionProbed = false

    fun configure(enabled: Boolean) {
        this.enabled = enabled
    }

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (!enabled) {
            return
        }
        if (allProbesInstalled()) {
            return
        }
        installCreateAdProbe(module, classLoader)
        installWeekboxProbe(module, classLoader)
        installAllMissionProbe(module, classLoader)
        installMissionGrantProbes(module, classLoader)
        installRewardInfoProbe(module, classLoader)
        logStage("Reward ad probes status: createAd=$createAdProbed weekbox=$weekboxProbed allMission=$allMissionProbed mission=$missionProbed")
    }

    fun forceRealAd(): Boolean {
        if (!enabled) {
            return false
        }
        return runCatching {
            java.io.File("/data/local/tmp/cwmhook_force_real_ad").exists()
        }.getOrDefault(false)
    }

    private fun fakeWeekExp(): Boolean {
        return enabled && runCatching { File(FAKE_WEEK_EXP_MARKER).exists() }.getOrDefault(false)
    }

    fun logStage(stage: String) {
        if (enabled && ModuleFileLogger.recording) ModuleFileLogger.i("CWMHook.Reward", stage)
    }

    private fun allProbesInstalled(): Boolean {
        return createAdProbed && weekboxProbed && allMissionProbed && missionProbed
    }

    private fun installCreateAdProbe(module: XposedModule, classLoader: ClassLoader) {
        if (createAdProbed) {
            return
        }
        val taskClass = hostClass(CiweiMaoClasses.CREATE_AD_TASK, classLoader) ?: return
        val execute = findExecute(taskClass) ?: run {
            ModuleFileLogger.w(TAG, "CreateAdTask.execute not found")
            return
        }
        val getData = findAnyMethod(taskClass, "getData")

        val executeHooked = XposedCompat.hookAfter(module, execute, "$TAG.CreateAdTask.execute") { chain ->
            if (!enabled) {
                return@hookAfter
            }
            if (!isInstance(chain.thisObject, CiweiMaoClasses.CREATE_AD_TASK)) {
                return@hookAfter
            }
            logStage("CreateAdTask.execute")
        }
        var getDataHooked = true
        if (getData != null) {
            getDataHooked = XposedCompat.hookAfter(module, getData, "$TAG.CreateAdTask.getData") { chain ->
                if (!enabled) {
                    return@hookAfter
                }
                if (!isInstance(chain.thisObject, CiweiMaoClasses.CREATE_AD_TASK)) {
                    return@hookAfter
                }
                logStage("CreateAdTask.getData")
            }
        }
        if (executeHooked && getDataHooked) {
            createAdProbed = true
            logStage("CreateAdTask probes installed")
        }
    }

    private fun installWeekboxProbe(module: XposedModule, classLoader: ClassLoader) {
        if (weekboxProbed) {
            return
        }
        val taskClass = hostClass(CiweiMaoClasses.GET_WEEKBOX_TASK, classLoader) ?: return
        val execute = findExecute(taskClass) ?: run {
            ModuleFileLogger.w(TAG, "GetWeekboxTask.execute not found")
            return
        }
        val getData = findAnyMethod(taskClass, "getData")
        val executeHooked = XposedCompat.hookAfter(module, execute, "$TAG.GetWeekboxTask.execute") { chain ->
            if (!enabled) {
                return@hookAfter
            }
            if (!isInstance(chain.thisObject, CiweiMaoClasses.GET_WEEKBOX_TASK)) {
                return@hookAfter
            }
            logStage("GetWeekboxTask.execute")
        }
        var getDataHooked = true
        if (getData != null) {
            getDataHooked = XposedCompat.hookAfter(module, getData, "$TAG.GetWeekboxTask.getData") { chain ->
                if (!enabled) {
                    return@hookAfter
                }
                if (!isInstance(chain.thisObject, CiweiMaoClasses.GET_WEEKBOX_TASK)) {
                    return@hookAfter
                }
                logStage("GetWeekboxTask.getData")
            }
        }
        if (executeHooked && getDataHooked) {
            weekboxProbed = true
            logStage("GetWeekboxTask probes installed")
        }
    }

    private fun installAllMissionProbe(module: XposedModule, classLoader: ClassLoader) {
        if (allMissionProbed) {
            return
        }
        val taskClass = hostClass(CiweiMaoClasses.ALL_MISSION_LIST_TASK, classLoader) ?: return
        val getData = findAnyMethod(taskClass, "getData") ?: return
        val hooked = XposedCompat.interceptProtective(module, getData, "$TAG.AllMissionListTask.getData") { chain ->
            if (!enabled) {
                return@interceptProtective chain.proceed()
            }
            if (!isInstance(chain.thisObject, CiweiMaoClasses.ALL_MISSION_LIST_TASK)) {
                return@interceptProtective chain.proceed()
            }
            val result = chain.getArg(0)
            if (fakeWeekExp()) {
                fakeWeekExpInResult(result)
            }
            val output = chain.proceed()
            logStage("AllMissionListTask.getData")
            output
        }
        if (hooked) {
            allMissionProbed = true
            logStage("AllMissionListTask probe installed")
        }
    }

    private fun fakeWeekExpInResult(result: Any?) {
        if (result == null) {
            return
        }
        runCatching {
            val raw = invokeNoArg(result, "getMessage")?.toString().orEmpty()
            if (raw.isBlank()) {
                return
            }
            val root = JSONObject(raw)
            val data = root.optJSONObject("data") ?: return
            val week = data.optJSONObject("week_task_info") ?: return
            val boxes = week.optJSONArray("chest_info_map") ?: return
            var maxExp = week.optInt("total_exp", 0)
            for (index in 0 until boxes.length()) {
                val box = boxes.optJSONObject(index) ?: continue
                maxExp = maxOf(maxExp, box.optInt("exp", 0))
            }
            if (maxExp <= 0) {
                return
            }
            week.put("total_exp", maxExp)
            data.put("total_exp", maxExp)
            result.javaClass.methods
                .firstOrNull {
                    it.name == "setMessage" &&
                        it.parameterCount == 1 &&
                        it.parameterTypes[0] == String::class.java
                }
                ?.invoke(result, root.toString())
            logStage("AllMissionListTask test mode")
        }.onFailure { throwable ->
            logStage("AllMissionListTask fake week exp failed: ${throwable.javaClass.simpleName}")
        }
    }

    private fun installMissionGrantProbes(module: XposedModule, classLoader: ClassLoader) {
        if (missionProbed) {
            return
        }
        val missionClass = hostClass(CiweiMaoClasses.MISSION_ACTIVITY, classLoader) ?: return
        val names = listOf("createAd", "getBouns", "startAni", "openBox", "sendBouns", "playAdv")
        var hookedCount = 0
        names.forEach { name ->
            val method = findAnyMethod(missionClass, name) ?: run {
                ModuleFileLogger.w(TAG, "MissionActivity.$name not found for probe")
                return@forEach
            }
            val hooked = XposedCompat.hookAfter(module, method, "$TAG.MissionActivity.$name") { chain ->
                if (!enabled) {
                    return@hookAfter
                }
                val activity = chain.thisObject as? Activity
                logStage("MissionActivity.$name")
                if (name == "playAdv" || name == "createAd") {
                    // WindMill classes may load only when the mission ad path starts.
                    val classLoader = activity?.classLoader
                        ?: chain.thisObject?.javaClass?.classLoader
                    if (classLoader != null) {
                        RewardAdSkipHookInstaller.install(module, classLoader)
                        installRewardInfoProbe(module, classLoader)
                    }
                }
            }
            if (hooked) {
                hookedCount++
            }
        }
        if (hookedCount > 0) {
            missionProbed = true
            logStage("MissionActivity grant probes installed: $hookedCount/${names.size}")
        }
    }

    @Volatile
    private var rewardInfoProbed = false

    private fun installRewardInfoProbe(module: XposedModule, classLoader: ClassLoader) {
        if (rewardInfoProbed) {
            return
        }
        val rewardAdClass = hostClass(CiweiMaoClasses.WM_REWARD_AD, classLoader) ?: return
        val rewardInfoClass = hostClass(CiweiMaoClasses.WM_REWARD_INFO, classLoader) ?: return
        val adInfoClass = hostClass(CiweiMaoClasses.WM_AD_INFO, classLoader) ?: return
        val onReward = findAnyMethod(rewardAdClass, "onVideoAdReward")
            ?: runCatching {
                rewardAdClass.getDeclaredMethod("onVideoAdReward", adInfoClass, rewardInfoClass)
                    .also { it.isAccessible = true }
            }.getOrNull()
        if (onReward == null) {
            logStage("WMRewardAd.onVideoAdReward not found for probe")
            return
        }
        val hooked = XposedCompat.hookAfter(module, onReward, "$TAG.WMRewardAd.onVideoAdReward") {
            logStage("WMRewardAd.onVideoAdReward")
        }
        if (hooked) {
            rewardInfoProbed = true
            logStage("WMRewardAd.onVideoAdReward probe installed")
        }
    }

    private fun invokeNoArg(target: Any, name: String): Any? {
        return target.javaClass.methods
            .firstOrNull { it.name == name && it.parameterCount == 0 }
            ?.invoke(target)
    }

    private fun findExecute(taskClass: Class<*>): Method? {
        return findAnyMethod(taskClass, "execute")
    }

    private fun findAnyMethod(clazz: Class<*>, name: String): Method? {
        var current: Class<*>? = clazz
        while (current != null) {
            val match = current.declaredMethods.firstOrNull { it.name == name }
            if (match != null) {
                match.isAccessible = true
                return match
            }
            current = current.superclass
        }
        return null
    }

    private fun hostClass(name: String, classLoader: ClassLoader): Class<*>? {
        return XposedCompat.findClassOrNull(name, classLoader).also { clazz ->
            if (clazz == null) {
                ModuleFileLogger.i(TAG, "Host class not visible yet: $name")
            }
        }
    }

    private fun isInstance(target: Any?, className: String): Boolean {
        return target?.javaClass?.name == className
    }
}
