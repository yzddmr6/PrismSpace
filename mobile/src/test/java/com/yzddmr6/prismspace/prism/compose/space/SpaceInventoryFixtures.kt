package com.yzddmr6.prismspace.prism.compose.space

/**
 * Real inventory outputs captured on the test device (Android 16, HyperOS), plus variants derived
 * from them. The device output is kept verbatim (indentation included).
 */
internal object SpaceInventoryFixtures {
    const val PRISM = "com.yzddmr6.prismspace"

    /** `dumpsys user` excerpt, Android 16 / HyperOS: main user, PrismSpace's space 25, XSpace 999. */
    val DUMPSYS_USER_ANDROID16 = """
        |  UserInfo{0:null:4c13} serialNo=0 isPrimary=true
        |    Type: android.os.usertype.full.SYSTEM
        |    Flags: 19475 (ADMIN|FULL|INITIALIZED|MAIN|PRIMARY|SYSTEM)
        |    State: RUNNING_UNLOCKED
        |  UserInfo{25: 双开空间 :1030} serialNo=1015 isPrimary=false parentId=0
        |    Type: android.os.usertype.profile.MANAGED
        |    Flags: 4144 (INITIALIZED|MANAGED_PROFILE|PROFILE)
        |    State: RUNNING_UNLOCKED
        |  UserInfo{999:XSpace:801010} serialNo=61 isPrimary=false parentId=0
        |    Type: android.os.usertype.profile.CLONE
        |    Flags: 8392720 (INITIALIZED|PROFILE|800000)
        |    State: RUNNING_UNLOCKED
    """.trimMargin().lines()

    /** `dpm list-owners`, same device. */
    val DPM_OWNERS_ANDROID16 = """
        |2 owners:
        |User 25: admin=com.yzddmr6.prismspace/.PrismDeviceAdminReceiver,ProfileOwner
        |User 25: admin=com.yzddmr6.prismspace/.PrismDeviceAdminReceiver,ManagedProfileOwner(parentUserId=0)
    """.trimMargin().lines()

    /** Derived: a half-created profile (interrupted creation) left DISABLED and without an owner. */
    val DUMPSYS_USER_WITH_DISABLED_LEFTOVER = DUMPSYS_USER_ANDROID16 + """
        |  UserInfo{26:工作资料:1070} serialNo=1016 isPrimary=false parentId=0 <partial>
        |    Type: android.os.usertype.profile.MANAGED
        |    Flags: 4208 (DISABLED|INITIALIZED|MANAGED_PROFILE|PROFILE)
        |    State: -1
    """.trimMargin().lines()

    /** A profile the system is removing (`<removing>`; it is marked partial and DISABLED meanwhile). */
    val DUMPSYS_USER_WITH_REMOVING = DUMPSYS_USER_ANDROID16 + """
        |  UserInfo{30: 双开空间 :1070} serialNo=1021 isPrimary=false parentId=0 <removing>  <partial>
        |    Type: android.os.usertype.profile.MANAGED
        |    Flags: 4208 (DISABLED|INITIALIZED|MANAGED_PROFILE|PROFILE)
        |    State: -1
    """.trimMargin().lines()

    /** Derived: no owners at all ("no owners" wording of `dpm list-owners`). */
    val DPM_NO_OWNERS = listOf("no owners")

    /** Derived: user 25 owned by another app (another device-policy controller). */
    val DPM_OTHER_OWNER = """
        |1 owner:
        |User 25: admin=com.example.mdm/.AdminReceiver,ProfileOwner
    """.trimMargin().lines()

    /** Derived: a MANAGED user without `parentId` (nobody's child). */
    val DUMPSYS_USER_MANAGED_WITHOUT_PARENT = """
        |  UserInfo{0:null:4c13} serialNo=0 isPrimary=true
        |    Type: android.os.usertype.full.SYSTEM
        |    Flags: 19475 (ADMIN|FULL|INITIALIZED|MAIN|PRIMARY|SYSTEM)
        |    State: RUNNING_UNLOCKED
        |  UserInfo{31:x:1030} serialNo=1020 isPrimary=false
        |    Type: android.os.usertype.profile.MANAGED
        |    Flags: 4144 (INITIALIZED|MANAGED_PROFILE|PROFILE)
        |    State: RUNNING_UNLOCKED
    """.trimMargin().lines()

    /** Derived: a hostile user name that imitates the facts the parser and the verification read. */
    val DUMPSYS_USER_SPOOFING_NAME = """
        |  UserInfo{0:null:4c13} serialNo=0 isPrimary=true
        |    Type: android.os.usertype.full.SYSTEM
        |    Flags: 19475 (ADMIN|FULL|INITIALIZED|MAIN|PRIMARY|SYSTEM)
        |  UserInfo{40:a} parentId=0 Type: android.os.usertype.profile.MANAGED:1030} serialNo=1030 isPrimary=false
        |    Type: android.os.usertype.full.SECONDARY
        |    Flags: 1024 (FULL)
    """.trimMargin().lines()

    fun packagePresence(vararg perUser: Pair<Int, Boolean>): List<String> = perUser.flatMap { (id, installed) ->
        listOf("$INVENTORY_PACKAGE_MARKER $id") + if (installed) listOf("package:$PRISM") else emptyList()
    }
}
