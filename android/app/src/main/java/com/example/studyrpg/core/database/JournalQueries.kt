package com.example.studyrpg.core.database

data class DayEffort(val date:String,val seconds:Long)
data class NamedEffort(val label:String,val seconds:Long)
data class SessionEffort(val sessionId:String,val seconds:Long)
data class TaskEffort(val nodeId:String?,val seconds:Long)
