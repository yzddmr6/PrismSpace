package com.yzddmr6.prismspace.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one glossary of user-visible copy (presentation-truth spec, "术语表唯一"), scanned over every
 * string resource of the three locales:
 *
 * | meaning                         | zh                  | zh-TW               | en                    |
 * |---------------------------------|---------------------|---------------------|-----------------------|
 * | one clone stopped, not startable| 冻结 / 解冻 / 已冻结  | 凍結 / 解凍 / 已凍結  | Freeze / Unfreeze / Frozen |
 * | the whole dual space off        | 暂停 / 恢复 / 已暂停  | 暫停 / 恢復 / 已暫停  | Pause / Resume / Paused |
 * | putting an app into the space   | 添加分身；分身        | 新增分身；分身        | Add clone; clone       |
 * | the three modes                 | 普通模式 / Shizuku 模式 / Root 模式 | 一般模式 / Shizuku 模式 / Root 模式 | Normal mode / Shizuku mode / Root mode |
 * | the entry choosing the mode     | 权限模式              | 權限模式              | Permission mode        |
 * | the two spaces                  | 主空间 / 双开空间     | 主空間 / 雙開空間     | main space / dual space |
 * | the link between them           | 连接 / 重新连接       | 連線 / 重新連線       | connection / Reconnect |
 * | notifications off, and its fix  | 通知未开启 / 开启     | 通知未開啟 / 開啟     | Notifications are off / Turn on |
 *
 * A rule matches the banned words of one meaning, in context where the word alone is also correct
 * for another meaning (暂停 is right for the space and wrong for a clone). The allowlist holds only
 * entries that quote system UI wording while guiding the user into system settings, each by name.
 */
class PrismGlossaryContractTest {

    private data class Rule(val id: String, val pattern: Regex)

    /** One clause: the context a word is judged in never crosses punctuation. */
    private val zhClause = "[^，。；：、！？\\s「」“”（）()]"

    private val zhRules = listOf(
        Rule("clone.stop", Regex("挂起|休眠|停用")),
        Rule("clone.pause", Regex("暂停$zhClause{0,6}分身|分身$zhClause{0,8}暂停")),
        Rule("clone.resume", Regex("恢复(这个|该|此|全部|所有)?分身|分身(已|被|仍)?恢复")),
        Rule("space.freeze", Regex("(冻结|解冻)(整个|全部|双开|主)?空间|空间(已|被)?(冻结|解冻)")),
        Rule("space.quiet", Regex("安静模式|关闭工作应用")),
        Rule("add.clone", Regex("克隆")),
        Rule("add.copy", Regex("复制$zhClause{0,2}应用|应用复制")),
        Rule("add.dualopen", Regex("(已|未)双开|双开应用|双开某")),
        Rule("mode.name", Regex("系统确认安装|文件同步|文件方式|Shizuku ?/ ?(ADB|Sui)|\\bADB\\b|\\bPlay\\b|高级修复|诊断与修复|跨用户")),
        Rule("mode.entry", Regex("运行模式|添加分身方式|添加方式")),
        Rule("space.profile", Regex("资料|(?i:profile)")),
        Rule("link.bridge", Regex("桥|(?i:shuttle)")),
    )

    private val twRules = listOf(
        Rule("clone.stop", Regex("掛起|休眠|停用")),
        Rule("clone.pause", Regex("暫停$zhClause{0,6}分身|分身$zhClause{0,8}暫停")),
        Rule("clone.resume", Regex("恢復(這個|該|此|全部|所有)?分身|分身(已|被|仍)?恢復")),
        Rule("space.freeze", Regex("(凍結|解凍)(整個|全部|雙開|主)?空間|空間(已|被)?(凍結|解凍)")),
        Rule("space.quiet", Regex("安靜模式|關閉工作應用")),
        Rule("add.clone", Regex("克隆")),
        Rule("add.copy", Regex("複製$zhClause{0,2}應用|應用程式?複製")),
        Rule("add.dualopen", Regex("(已|未)雙開|雙開應用|雙開某")),
        Rule("mode.name", Regex("系統確認安裝|檔案同步|檔案方式|Shizuku ?/ ?(ADB|Sui)|\\bADB\\b|\\bPlay\\b|進階修復|跨使用者")),
        Rule("mode.entry", Regex("運行模式|執行模式|新增分身方式|新增方式|添加分身方式")),
        Rule("space.profile", Regex("工作資料|設定檔|(?i:profile)")),
        Rule("link.bridge", Regex("橋|跨資料|(?i:shuttle)")),
    )

    private val enRules = listOf(
        Rule("clone.stop", Regex("\\bsuspend\\w*|\\bhibernat\\w*|\\bdeactivat\\w*", RegexOption.IGNORE_CASE)),
        Rule("clone.pause", Regex(
            "\\b(pause[sd]?|pausing|resum(e|ed|ing))\\s+(the\\s+|this\\s+|all\\s+|a\\s+)?clones?\\b|\\bclones?\\s+(is\\s+|are\\s+|was\\s+|were\\s+)?(still\\s+)?(paused|resumed)\\b",
            RegexOption.IGNORE_CASE,
        )),
        Rule("space.freeze", Regex(
            "\\b(freez\\w*|unfreez\\w*)\\s+(the\\s+)?(dual\\s+|entire\\s+|whole\\s+)?space\\b|\\bspace\\s+(is\\s+|was\\s+)?(frozen|unfrozen)\\b",
            RegexOption.IGNORE_CASE,
        )),
        Rule("space.quiet", Regex("quiet mode|turn off work apps", RegexOption.IGNORE_CASE)),
        Rule("add.clone", Regex(
            "\\bcloning\\b|\\bcloned\\b|\\bclone (it|them|an?|the|this|to)\\b|\\bclone %|\\bclone space\\b|\\bdual[- ]open",
            RegexOption.IGNORE_CASE,
        )),
        Rule("add.copy", Regex("\\bcop(y|ies|ied|ying) (the |an? |installed )?apps?\\b|\\bapp copy\\b", RegexOption.IGNORE_CASE)),
        Rule("mode.name", Regex(
            "system-confirmed|file sync|shizuku ?/ ?(adb|sui)|standard mode|\\badb\\b|\\bplay\\b|advanced repair|cross-user",
            RegexOption.IGNORE_CASE,
        )),
        Rule("mode.entry", Regex("\\brun mode\\b|how clones are added|\\bclone method\\b|\\badd method\\b", RegexOption.IGNORE_CASE)),
        Rule("space.profile", Regex("\\bprofiles?\\b", RegexOption.IGNORE_CASE)),
        Rule("link.bridge", Regex("\\bbridg\\w*|cross-profile|\\bshuttle\\b", RegexOption.IGNORE_CASE)),
    )

    private val rulesByLocale = mapOf("values" to enRules, "values-zh" to zhRules, "values-zh-rTW" to twRules)

    /**
     * Quotes of system UI wording while guiding the user into system settings — and nothing else.
     * Key: "<locale>/<resource name>"; value: the rules the quote is exempt from.
     */
    private val allowlist: Map<String, Set<String>> = buildMap {
        fun quote(name: String, vararg rules: String) = rulesByLocale.keys.forEach { put("$it/$name", rules.toSet()) }
        // Setup errors that send the user to system settings to remove another 「工作资料」/"Work profile".
        quote("setup_error_provisioning_blocked_by_profile", "space.profile")
        quote("setup_error_provisioning_disallowed_slot_occupied", "space.profile")
        // Deleting a space PrismSpace does not own: system settings →「工作资料」→「移除工作资料」.
        quote("lz_pf_delete_not_owner_body", "space.profile")
        quote("fail_delete_needs_system_settings_body", "space.profile")
        // Another app's space, named by the system's type: it is removed in system settings.
        quote("lz_space_kind_managed", "space.profile")
        quote("lz_slot_holder_owned", "space.profile")
        quote("lz_slot_holder_managed", "space.profile")
        quote("fail_subject_slot_holder", "space.profile")
        // Pausing the space from the notification on a system where only system settings can do it.
        quote("toast_manual_quiet_mode", "space.profile")
    }

    /** The short labels whose meaning the context rules cannot see: each must use its glossary term. */
    private val anchors: Map<String, Map<String, String>> = mapOf(
        "values-zh" to mapOf(
            "lz_app_freeze" to "冻结", "lz_app_unfreeze" to "解冻", "lz_vm_chip_paused" to "已冻结",
            "lz_space_row_resume" to "解冻", "lz_space_batch_freeze" to "冻结", "lz_space_batch_unfreeze" to "解冻",
            "lz_set_suspend_title" to "冻结全部分身",
            "lz_home_tag_suspended" to "已暂停", "lz_home_profile_suspended" to "已暂停",
            "fail_space_paused_title" to "已暂停", "lz_set_resume_title" to "恢复",
            "lz_mode_normal" to "普通模式", "lz_mode_shizuku" to "Shizuku 模式", "lz_mode_root" to "Root 模式",
            "lz_set_run_mode" to "权限模式", "lz_set_group_clone_method" to "权限模式", "lz_home_run_mode" to "权限模式",
            "fail_action_change_clone_mode" to "权限模式", "fail_action_open_root_manager_hint" to "权限模式",
            "lz_home_task_add_clone" to "添加分身", "lz_set_reconnect_title" to "重新连接",
            "action_restart_space" to "锁定", "action_pause_in_settings" to "暂停",
            "lz_notif_off_title" to "通知未开启", "lz_notif_off_enable" to "开启",
        ),
        "values-zh-rTW" to mapOf(
            "lz_app_freeze" to "凍結", "lz_app_unfreeze" to "解凍", "lz_vm_chip_paused" to "已凍結",
            "lz_space_row_resume" to "解凍", "lz_space_batch_freeze" to "凍結", "lz_space_batch_unfreeze" to "解凍",
            "lz_set_suspend_title" to "凍結全部分身",
            "lz_home_tag_suspended" to "已暫停", "lz_home_profile_suspended" to "已暫停",
            "fail_space_paused_title" to "已暫停", "lz_set_resume_title" to "恢復",
            "lz_mode_normal" to "一般模式", "lz_mode_shizuku" to "Shizuku 模式", "lz_mode_root" to "Root 模式",
            "lz_set_run_mode" to "權限模式", "lz_set_group_clone_method" to "權限模式", "lz_home_run_mode" to "權限模式",
            "fail_action_change_clone_mode" to "權限模式", "fail_action_open_root_manager_hint" to "權限模式",
            "lz_home_task_add_clone" to "新增分身", "lz_set_reconnect_title" to "重新連線",
            "action_restart_space" to "鎖定", "action_pause_in_settings" to "暫停",
            "lz_notif_off_title" to "通知未開啟", "lz_notif_off_enable" to "開啟",
        ),
        "values" to mapOf(
            "lz_app_freeze" to "Freeze", "lz_app_unfreeze" to "Unfreeze", "lz_vm_chip_paused" to "Frozen",
            "lz_space_row_resume" to "Unfreeze", "lz_space_batch_freeze" to "Freeze", "lz_space_batch_unfreeze" to "Unfreeze",
            "lz_set_suspend_title" to "Freeze all clones",
            "lz_home_tag_suspended" to "Paused", "lz_home_profile_suspended" to "Paused",
            "fail_space_paused_title" to "paused", "lz_set_resume_title" to "Resume",
            "lz_mode_normal" to "Normal mode", "lz_mode_shizuku" to "Shizuku mode", "lz_mode_root" to "Root mode",
            "lz_set_run_mode" to "Permission mode", "lz_set_group_clone_method" to "Permission mode", "lz_home_run_mode" to "Permission mode",
            "fail_action_change_clone_mode" to "permission mode", "fail_action_open_root_manager_hint" to "permission mode",
            "lz_home_task_add_clone" to "Add clone", "lz_set_reconnect_title" to "Reconnect",
            "action_restart_space" to "Lock", "action_pause_in_settings" to "Pause",
            "lz_notif_off_title" to "Notifications are off", "lz_notif_off_enable" to "Turn on",
        ),
    )

    @Test
    fun `no banned word appears in any string resource`() {
        val violations = buildList {
            StringResourceFiles.MODULES.forEach { module ->
                rulesByLocale.forEach { (locale, rules) ->
                    StringResourceFiles.strings(module, locale).forEach { (name, text) ->
                        val exempt = allowlist["$locale/$name"].orEmpty()
                        rules.filter { it.id !in exempt }.forEach { rule ->
                            rule.pattern.find(text)?.let { add("$locale/$name [${rule.id}] «${it.value}» in: $text") }
                        }
                    }
                }
            }
        }
        assertEquals("Glossary violations (${violations.size}):\n" + violations.joinToString("\n"), emptyList<String>(), violations)
    }

    @Test
    fun `short labels use their glossary term`() {
        val all = rulesByLocale.keys.associateWith { locale ->
            StringResourceFiles.MODULES.fold(emptyMap<String, String>()) { acc, module -> acc + StringResourceFiles.strings(module, locale) }
        }
        val problems = anchors.flatMap { (locale, expected) ->
            expected.mapNotNull { (name, term) ->
                val text = all.getValue(locale)[name]
                when {
                    text == null -> null // key presence across locales is PrismLocaleContractTest's contract
                    !text.contains(term) -> "$locale/$name «$text» does not use «$term»"
                    else -> null
                }
            }
        }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test
    fun `the allowlist only exempts entries that still exist and still need it`() {
        allowlist.forEach { (key, ruleIds) ->
            val (locale, name) = key.split("/", limit = 2)
            val text = StringResourceFiles.MODULES.firstNotNullOfOrNull { StringResourceFiles.strings(it, locale)[name] }
            assertTrue("Allowlisted $key does not exist", text != null)
            val rules = rulesByLocale.getValue(locale).filter { it.id in ruleIds }
            assertEquals("Allowlisted $key names unknown rules", ruleIds.size, rules.size)
            rules.forEach { rule -> assertTrue("Allowlisted $key no longer needs ${rule.id}", rule.pattern.containsMatchIn(text!!)) }
        }
    }
}
