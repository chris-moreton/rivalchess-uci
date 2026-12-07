package com.netsensia.rivalchess.engine.type

import com.netsensia.rivalchess.consts.BITBOARD_NONE

class MoveDetail {
    internal var castle960: com.netsensia.rivalchess.engine.board.Castle960? = null

	@JvmField
	var movePiece = BITBOARD_NONE

	@JvmField
	var capturePiece = BITBOARD_NONE

	@JvmField
	var move = 0

	@JvmField
	var halfMoveCount: Int = 0

	@JvmField
	var castlePrivileges: Int = 0

	@JvmField
	var enPassantBitboard: Long = 0

	@JvmField
	var hashValue: Long = 0
}