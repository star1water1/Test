package com.novelcharacter.app.data.model

/**
 * 사건에 연결된 인물 한 명과, 그 인물이 사건의 당사자(태어난 인물·사망한 인물)인지.
 *
 * null은 **아직 정하지 않음**이다. 이 구분이 생기기 전에는 관련 인물 전원을 당사자로 다뤘으므로,
 * 날짜로 확인되지 않은 옛 연결을 '아님'으로 단정하지 않고 사용자가 정할 때까지 남겨 둔다.
 */
data class EventParticipant(val characterId: Long, val isSubject: Boolean? = null)
