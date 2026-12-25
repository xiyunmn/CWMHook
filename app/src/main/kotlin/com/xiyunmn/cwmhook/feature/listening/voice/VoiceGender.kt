package com.xiyunmn.cwmhook.feature.listening.voice

import org.json.JSONArray

/** 只使用明确的元数据、男女声标签和已核对的预置 ID。 */
internal enum class VoiceGender(val label: String) {
    MALE("男声"), FEMALE("女声");

    companion object {
        fun parse(value: String?): VoiceGender? = when (value?.trim()?.lowercase()) {
            "male", "男", "男性", "男声", "男音", "男童" -> MALE
            "female", "女", "女性", "女声", "女音", "女童" -> FEMALE
            else -> null
        }

        fun fromTags(tags: JSONArray?): VoiceGender? {
            if (tags == null) return null
            var found: VoiceGender? = null
            for (index in 0 until tags.length()) {
                val tag = parse(tags.opt(index) as? String) ?: continue
                if (found != null && found != tag) return null
                found = tag
            }
            return found
        }

        fun fromLabel(label: String): VoiceGender? {
            val male = label.contains(MALE.label)
            val female = label.contains(FEMALE.label)
            return when {
                male == female -> null
                male -> MALE
                else -> FEMALE
            }
        }

        private val token = Regex("(?:^|[-_.:])(female|male)(?=$|[-_.:])", RegexOption.IGNORE_CASE)

        fun fromId(id: String): VoiceGender? = parse(token.find(id)?.groupValues?.get(1))

        fun preset(kind: ProviderKind, id: String): VoiceGender? = when (kind) {
            ProviderKind.MIMO -> when (id) {
                "冰糖", "茉莉", "Mia", "Chloe" -> FEMALE
                "苏打", "白桦", "Milo", "Dean" -> MALE
                else -> null
            }
            ProviderKind.DOUBAO -> if (id == "zh_female_wanqudashu_moon_bigtts") null else fromId(id)
            ProviderKind.MINIMAX -> when (id) {
                "clever_boy", "cute_boy" -> MALE
                "lovely_girl" -> FEMALE
                else -> fromId(id)
            }
            ProviderKind.COSYVOICE -> cosyVoice(id)
            else -> null
        }

        // https://help.aliyun.com/zh/model-studio/cosyvoice-voice-list ，按预置音色特质核对。
        private fun cosyVoice(id: String): VoiceGender? = when (id) {
            "kabuleshen_v2", "libai_v2", "longanchong", "longanlang", "longanlang_v3",
            "longanshuo", "longanyang", "longanyue", "longanyue_v3", "longanyun",
            "longanyun_v3", "longanzhi", "longanzhi_v3", "longcheng_v2", "longcheng_v3",
            "longfei_v2", "longfei_v3", "longhan_v2", "longhan_v3", "longhao_v2",
            "longhao_v3", "longhouge", "longhouge_v3", "longjielidou_v2", "longjielidou_v3",
            "longjin_v2", "longlaobo", "longlaobo_v3", "longlaotie_v2", "longlaotie_v3",
            "longnan_v2", "longnan_v3", "longniuniu", "longniuniu_v3", "longsanshu",
            "longsanshu_v3", "longshange", "longshange_v3", "longshao_v2", "longshu_v2",
            "longshu_v3", "longshuo_v2", "longshuo_v3", "longtian_v2", "longtian_v3",
            "longxiaocheng_v2", "longxiu_v2", "longxiu_v3", "longyichen", "longyichen_v3",
            "longyingcui", "longyingxun", "longyingxun_v3", "longze_v2", "longze_v3",
            "longzhe_v2", "longzhe_v3" -> MALE
            "longanhuan", "longanhuan_v3", "longanli", "longanli_v3", "longanling",
            "longanling_v3", "longanmin", "longanmin_v3", "longanpei", "longanping",
            "longanqin", "longanqin_v3", "longanran", "longanran_v3", "longanrou",
            "longanrou_v3", "longantai_v3", "longanwen", "longanwen_v3", "longanxuan",
            "longanxuan_v3", "longanya", "longanya_v3", "longbaizhi", "longdaiyu",
            "longdaiyu_v3", "longfeifei_v2", "longfeifei_v3", "longhua_v2", "longhua_v3",
            "longhuhu", "longhuhu_v3", "longjiaxin_v3", "longjiayi_v2", "longjiayi_v3",
            "longjing_v2", "longjixin", "longke_v2", "longlaoyi", "longlaoyi_v3",
            "longling_v2", "longling_v3", "longmiao_v2", "longmiao_v3", "longqiang_v2",
            "longqiang_v3", "longtao_v2", "longwan_v2", "longwan_v3", "longwanjun",
            "longwanjun_v3", "longxian_v2", "longxian_v3", "longxiaobai_v2", "longxiaochun_v2",
            "longxiaochun_v3", "longxiaoxia_v2", "longxiaoxia_v3", "longxing_v2", "longxing_v3",
            "longyan_v2", "longyan_v3", "longyingbing", "longyingda", "longyingjing",
            "longyingjing_v3", "longyingling", "longyingling_v3", "longyingmu", "longyingmu_v3",
            "longyingtao", "longyingtao_v3", "longyingtian", "longyingxiao", "longyingxiao_v3",
            "longyingyan", "longyuan_v2", "longyuan_v3", "longyue_v2", "longyue_v3",
            "longyumi_v2", "longyumi_v3", "loongbella_v2", "loongbella_v3", "loongstella_v2" -> FEMALE
            else -> null
        }
    }
}
