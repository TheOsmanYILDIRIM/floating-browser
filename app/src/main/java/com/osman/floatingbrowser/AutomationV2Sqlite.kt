package com.osman.floatingbrowser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Private transactional journal; the legacy preferences and data are never migrated here. */
internal class V2SqlitePersistence(context:Context):
    SQLiteOpenHelper(context.applicationContext,"automation-v2.db",null,1),V2Persistence {
    override fun onConfigure(db:SQLiteDatabase) {
        super.onConfigure(db)
        db.execSQL("PRAGMA synchronous=FULL")
    }
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE journal (id INTEGER PRIMARY KEY CHECK(id=1), revision INTEGER NOT NULL, body TEXT NOT NULL)")
        db.insertOrThrow("journal",null,values(V2Snapshot(),true))
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        error("Unsupported V2 journal upgrade")
    }
    private fun values(s:V2Snapshot,initial:Boolean=false)=ContentValues().apply{
        if(initial)put("id",1)
        put("revision",s.revision)
        put("body",V2Codec.encode(s))
    }
    override fun load():V2Snapshot=readableDatabase.rawQuery("SELECT revision,body FROM journal WHERE id=1",null).use{c->
        check(c.moveToFirst())
        V2Codec.decode(c.getString(1)).also{check(it.revision==c.getLong(0))}
    }
    override fun compareAndSet(expectedRevision:Long,next:V2Snapshot):Boolean {
        require(next.revision==expectedRevision+1)
        val db=writableDatabase
        db.beginTransaction()
        try {
            val count=db.update("journal",values(next),"id=1 AND revision=?",arrayOf(expectedRevision.toString()))
            check(count<=1)
            db.setTransactionSuccessful()
            return count==1
        } finally { db.endTransaction() }
    }
}
