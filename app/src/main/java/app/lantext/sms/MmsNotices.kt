package app.lantext.sms

import android.provider.Telephony

/** The carrier's "a picture message is waiting" row. It holds no message, and no conversation shows it. */
private const val MMS_NOTIFICATION_IND = 130

fun isMmsNotice(type: Int): Boolean = type == MMS_NOTIFICATION_IND

/** Leaves those rows out of a query on the MMS table, so one that never downloads is not "unread". */
const val MMS_NOT_NOTICE = "(${Telephony.Mms.MESSAGE_TYPE} IS NULL OR ${Telephony.Mms.MESSAGE_TYPE}!=$MMS_NOTIFICATION_IND)"
