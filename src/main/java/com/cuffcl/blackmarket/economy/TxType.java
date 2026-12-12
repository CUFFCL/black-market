package com.cuffcl.blackmarket.economy;

/** Why a Dirty Money balance changed. Stored in the transaction history. */
public enum TxType {
    ADMIN_GIVE,
    ADMIN_REMOVE,
    ADMIN_SET,
    PURCHASE,
    QUEST,
    MINIGAME,
    EXCHANGE,
    API,
    FIRST_FINDER,
    /** Dirty Money moved into auction escrow when a bid was placed. */
    AUCTION_BID,
    /** Escrow given back: outbid, or the auction was cancelled. */
    AUCTION_REFUND,
    /** Sent to another player with /dirtymoney pay (1.0.8). Never counts as spent. */
    PLAYER_TRANSFER_OUT,
    /** Received from another player with /dirtymoney pay (1.0.8). Never counts as earned. */
    PLAYER_TRANSFER_IN
}
