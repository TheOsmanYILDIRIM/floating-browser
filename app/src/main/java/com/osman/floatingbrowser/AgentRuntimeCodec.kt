package com.osman.floatingbrowser

import org.json.JSONArray
import org.json.JSONObject

/** Local recovery metadata only. No grant, pending click or queued message is
 * restored as executable work. A new process requires new authorization. */
internal data class ArchivedLoop(val tab:String,val url:String,val count:Int,val state:String)
internal data class AgentRuntimeSnapshot(val teams:List<AgentTeam>,val outbox:List<OutboxAttempt>,val loops:List<ArchivedLoop>)
internal object AgentRuntimeCodec {
    private fun rows(a:JSONArray?,limit:Int)=if(a==null)emptyList() else
        (0 until minOf(a.length(),limit)).mapNotNull{a.optJSONObject(it)}
    private fun route(url:String,project:String)=url.takeIf{AgentProject.fromChat(it)==project}.orEmpty()
    fun encode(teams:List<AgentTeam>,outbox:List<OutboxAttempt>,loops:List<ArchivedLoop>):String{
        val groups=JSONArray()
        teams.takeLast(16).forEach{t->
            val workers=JSONArray()
            t.workers.take(3).forEach{w->
                val a=w.assignment
                workers.put(JSONObject().put("id",a.id).put("role",a.role.take(48)).put("task",a.task.take(500))
                    .put("ref",a.ref.take(300)).put("after",JSONArray(a.after.toList())).put("delay",a.delaySeconds)
                    .put("reasoning",a.reasoning).put("window",w.window.orEmpty()).put("state",w.state.name)
                    .put("note",w.note.take(500)).put("checkpoint",w.checkpoint.take(500))
                    .put("bound",route(w.boundUrl,t.project)).put("owned",route(w.ownedUrl,t.project)))
            }
            groups.put(JSONObject().put("root",t.root).put("url",t.rootUrl).put("project",t.project)
                .put("closed",t.closed&&!t.restoredPaused).put("workers",workers)
                .put("completion",t.completionDelivery?.name.orEmpty()))
        }
        val attempts=JSONArray()
        outbox.takeLast(256).forEach{o->attempts.put(JSONObject().put("id",o.id).put("root",o.root).put("tab",o.tab)
            .put("route",o.route).put("kind",o.kind).put("at",o.at).put("state",o.state.name))}
        val history=JSONArray()
        loops.takeLast(16).forEach{v->history.put(JSONObject().put("tab",v.tab).put("url",v.url)
            .put("count",v.count).put("state",v.state))}
        return JSONObject().put("version",1).put("teams",groups).put("outbox",attempts).put("loops",history).toString()
    }
    fun decode(raw:String):AgentRuntimeSnapshot{
        val o=JSONObject(raw)
        require(o.getInt("version")==1)
        val teams=rows(o.getJSONArray("teams"),16).mapNotNull{t->
            val root=t.optString("root").take(128)
            val url=t.optString("url")
            val project=AgentProject.fromChat(url)?:return@mapNotNull null
            if(root.isBlank()||project!=t.optString("project"))return@mapNotNull null
            val paused=!t.optBoolean("closed")
            val workers=rows(t.optJSONArray("workers"),3).mapNotNull{w->
                val id=w.optString("id")
                if(id !in setOf("A1","A2","A3"))return@mapNotNull null
                val state=runCatching{AgentWork.valueOf(w.optString("state"))}.getOrDefault(AgentWork.STOPPED)
                val terminal=state.terminal()
                val after=w.optJSONArray("after")
                val deps=(0 until minOf(after?.length()?:0,3)).map{after!!.optString(it)}.filter{it in setOf("A1","A2","A3")&&it!=id}.toSet()
                val assignment=AgentAssignment(id,w.optString("role").take(48),w.optString("task").take(500),
                    w.optString("ref").take(300),deps,w.optInt("delay").coerceIn(0,3600),w.optString("reasoning","inherit"))
                AgentWorker(assignment,w.optString("window").take(128).ifBlank{null},if(terminal)state else AgentWork.STOPPED,
                    note=(if(!terminal)"PAUSED (was "+state.name+"): " else "")+w.optString("note").take(450),
                    checkpoint=w.optString("checkpoint").take(500),boundUrl=route(w.optString("bound"),project),
                    ownedUrl=route(w.optString("owned"),project))
            }.distinctBy{it.assignment.id}
            val completion=runCatching{OutboxState.valueOf(t.optString("completion"))}.getOrNull().let{
                if(it==OutboxState.PENDING||it==OutboxState.SENT)OutboxState.UNCERTAIN else it
            }
            AgentTeam(root,url,project,0,workers,closed=true,completionQueued=completion!=null,
                completionDelivery=completion,restoredPaused=paused)
        }.distinctBy{it.root}
        val outbox=rows(o.getJSONArray("outbox"),256).mapNotNull{x->
            val id=x.optString("id").take(128)
            val state=runCatching{OutboxState.valueOf(x.optString("state"))}.getOrNull()?:return@mapNotNull null
            if(id.isBlank())return@mapNotNull null
            OutboxAttempt(id,x.optString("root").take(128),x.optString("tab").take(128),x.optString("route").take(2048),
                x.optString("kind").take(64),"",x.optLong("at"),if(state==OutboxState.PENDING||state==OutboxState.SENT)OutboxState.UNCERTAIN else state)
        }.distinctBy{it.id}
        val loops=rows(o.getJSONArray("loops"),16).mapNotNull{x->
            val tab=x.optString("tab").take(128)
            val url=x.optString("url").take(2048)
            if(tab.isBlank()||url.isBlank())return@mapNotNull null
            val state=x.optString("state")
            ArchivedLoop(tab,url,x.optInt("count").coerceAtLeast(0),if(state in setOf("DONE","STOPPED"))state else "PAUSED")
        }.distinctBy{it.tab}
        return AgentRuntimeSnapshot(teams,outbox,loops)
    }
}
