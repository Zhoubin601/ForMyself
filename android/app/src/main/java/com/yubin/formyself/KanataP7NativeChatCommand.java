package com.yubin.formyself;

import java.util.Map;

/**
 * Syntax-only boundary for the future private native chat transport.
 * A parsed command grants no access: the SQLite worker must separately verify
 * the actual native session and both scope IDs before dispatch and at write commit.
 * This class does not register an entry point or execute SQL.
 */
final class KanataP7NativeChatCommand {
    enum Kind { RUN_PRODUCT_RULE_WORLD, RUN_PRODUCT_LIFE_INSIGHT, LIST_MEMORY_CANDIDATES, INSPECT_MEMORY_CANDIDATE_OUTCOME, PREVIEW_MEMORY_CANDIDATE, NEXT_MEMORY_CANDIDATE, CONFIRM_MEMORY_CANDIDATE, CANCEL_MEMORY_CANDIDATE, RUN_ACTUAL_SOCIAL_WORLD, RUN_POST_REPLY_ORGANIZERS, RUN_ACTUAL_ORGANIZER, READ_CONVERSATION, SEND_MESSAGE, PREPARE_SOURCE_SEND, COMMIT_SOURCE_SEND, CANCEL_SOURCE_SEND, INSPECT_SOURCE_SEND, INSPECT_PENDING_SOURCE_SEND, LIST_WORLDS, LIST_CONVERSATIONS, PREPARE_SYNTHETIC_REPLY, COMMIT_SYNTHETIC_REPLY, PREPARE_FULL_REPLY, RECORD_FULL_REPLY_ATTEMPT, VERIFY_FULL_REPLY_DISPATCH, READ_NATIVE_REPLY_PROVIDER_RUNTIME, DISPATCH_NATIVE_REPLY_PROVIDER_FIXTURE, READ_CONFIGURED_NATIVE_REPLY_RUNTIME, DISPATCH_CONFIGURED_NATIVE_REPLY_PROVIDER, COMMIT_FULL_REPLY, PREPARE_GROUP_REPLY, RECORD_GROUP_REPLY_ATTEMPT, VERIFY_GROUP_REPLY_DISPATCH, COMMIT_GROUP_REPLY, INSPECT_WORLD_TITLE, INSPECT_CONVERSATION_TITLE, RENAME_WORLD, RENAME_CONVERSATION, CREATE_WORLD, LIST_CARDS, ATTACH_CARD, LIST_ACTORS, CREATE_GROUP, INSPECT_CONVERSATION_KIND, INSPECT_MESSAGE_REVISION, REVISE_MESSAGE, DELETE_MESSAGE, INSPECT_LIFE_BINDING, INSPECT_USAGE_TOTALS, PREPARE_LIFE_REMINDER, RECORD_LIFE_REMINDER_ATTEMPT, VERIFY_LIFE_REMINDER_DISPATCH, FINISH_LIFE_REMINDER, PREPARE_WEIGHT_INSIGHT, RECORD_WEIGHT_INSIGHT_ATTEMPT, VERIFY_WEIGHT_INSIGHT_DISPATCH, FINISH_WEIGHT_INSIGHT, PREPARE_ADDITIONAL_LIFE_INSIGHT, RECORD_ADDITIONAL_LIFE_INSIGHT_ATTEMPT, VERIFY_ADDITIONAL_LIFE_INSIGHT_DISPATCH, FINISH_ADDITIONAL_LIFE_INSIGHT, PREPARE_RECURRING_LIFE_INSIGHT, RECORD_RECURRING_LIFE_INSIGHT_ATTEMPT, VERIFY_RECURRING_LIFE_INSIGHT_DISPATCH, FINISH_RECURRING_LIFE_INSIGHT, PREPARE_AGGREGATE_LIFE_INSIGHT, RECORD_AGGREGATE_LIFE_INSIGHT_ATTEMPT, VERIFY_AGGREGATE_LIFE_INSIGHT_DISPATCH, FINISH_AGGREGATE_LIFE_INSIGHT, SET_LIFE_BINDING, SET_LIFE_GRANT, INSPECT_GROUP_LIMITS, SET_GROUP_LIMITS, SEND_DEFERRED_MESSAGE, LIST_DUE_DEFERRED_SCOPES, INSPECT_DEFERRED_REPLY, CANCEL_DEFERRED_REPLY, PREPARE_DEFERRED_FULL_REPLY, PREPARE_IMMEDIATE_DEFERRED_REPLY, FINISH_DEFERRED_FAILURE, PREPARE_DEFERRED_GROUP_REPLY, PREPARE_IMMEDIATE_DEFERRED_GROUP_REPLY, FINISH_DEFERRED_GROUP_FAILURE, INSPECT_REPLY_TIMING, SET_REPLY_TIMING, SEND_CONFIGURED_MESSAGE, INSPECT_DEFAULT_PRESET, INITIALIZE_DEFAULT_PRESET, INSPECT_WORLD_ACTIVITY, INSPECT_ACTOR_ACTIVITY, SET_WORLD_ACTIVITY, SET_ACTOR_ACTIVITY, LIST_ACTOR_SCHEDULES, INSPECT_ACTOR_SCHEDULE, CREATE_ACTOR_SCHEDULE, EDIT_ACTOR_SCHEDULE, DELETE_ACTOR_SCHEDULE, INSPECT_WORLD_POLICY, SET_WORLD_POLICY, ADVANCE_MANUAL_WINDOW, LIST_WORLD_ACTIVITY, INSPECT_PRIVATE_ACTIVITY_SCENE, INSPECT_GROUP_ACTIVITY_LINK, PREVIEW_WORLD_EVENT_REVIEW, NEXT_WORLD_EVENT_REVIEW, CONFIRM_WORLD_EVENT_REVIEW, CANCEL_WORLD_EVENT_REVIEW, INSPECT_WORLD_EVENT_REVIEW_OUTCOME, PREVIEW_CANDIDATE_EVENT, CONFIRM_CANDIDATE_EVENT, CANCEL_CANDIDATE_EVENT, INSPECT_CANDIDATE_EVENT_OUTCOME }

    record Request(Kind kind, String worldId, String conversationId, String text, String cursor, String payload, long expectedRevision) {
        Request(Kind kind,String worldId,String conversationId,String text,String cursor,String payload){
            this(kind,worldId,conversationId,text,cursor,payload,0);
        }
        Request(Kind kind, String worldId, String conversationId, String text, String cursor) {
            this(kind, worldId, conversationId, text, cursor, null);
        }
        Request(Kind kind, String worldId, String conversationId, String text) {
            this(kind, worldId, conversationId, text, null);
        }
        // Do not place stored chat scope or message content in incidental log output.
        @Override public String toString() {
            return "P7NativeChatRequest[" + kind + "]";
        }
    }

    private KanataP7NativeChatCommand() {}

    static Request parse(Map<?, ?> input) {
        if (input == null) throw invalid();
        Object type = input.get("type");
        if(type instanceof String&&java.util.Set.of("listMemoryCandidates","inspectMemoryCandidateOutcome","previewMemoryCandidate","nextMemoryCandidate","confirmMemoryCandidate","cancelMemoryCandidate").contains(type)){
            boolean list="listMemoryCandidates".equals(type),inspect="inspectMemoryCandidateOutcome".equals(type),preview="previewMemoryCandidate".equals(type),confirm="confirmMemoryCandidate".equals(type);
            var keys=new java.util.HashSet<>(java.util.Set.of("type","worldId","conversationId","instanceId"));
            if(list){if(input.containsKey("cursor"))keys.add("cursor");}
            else{keys.add("memoryId");if(!inspect)keys.add(preview?"revision":"ticket");if(confirm)keys.add("decision");}
            if(!input.keySet().equals(keys))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=requireText(input.get("conversationId"),200),actor=requireText(input.get("instanceId"),200);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!conversation.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}")||!actor.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
            if(list){
                String cursor=input.containsKey("cursor")?requireText(input.get("cursor"),200):null;
                if(cursor!=null&&!cursor.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
                return new Request(Kind.LIST_MEMORY_CANDIDATES,world,conversation,actor,cursor);
            }
            String id=requireText(input.get("memoryId"),200);if(!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
            if(inspect)return new Request(Kind.INSPECT_MEMORY_CANDIDATE_OUTCOME,world,conversation,actor,id);
            if(preview){long revision=roleControlRevision(input.get("revision"));if(revision<1)throw invalid();return new Request(Kind.PREVIEW_MEMORY_CANDIDATE,world,conversation,actor,id,null,revision);}
            String ticket=requireText(input.get("ticket"),36);if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw invalid();
            if(confirm){String decision=requireText(input.get("decision"),12);if(!java.util.Set.of("adopt","dismiss").contains(decision))throw invalid();return new Request(Kind.CONFIRM_MEMORY_CANDIDATE,world,conversation,actor,id,ticket,"adopt".equals(decision)?1:2);}
            return new Request("nextMemoryCandidate".equals(type)?Kind.NEXT_MEMORY_CANDIDATE:Kind.CANCEL_MEMORY_CANDIDATE,world,conversation,actor,id,ticket);
        }
        if("runActualSocialWorld".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId")))throw invalid();
            String world=requireText(input.get("worldId"),128);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))throw invalid();
            return new Request(Kind.RUN_ACTUAL_SOCIAL_WORLD,world,null,null);
        }
        if("runPostReplyOrganizers".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId","conversationId","sourceId")))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=requireText(input.get("conversationId"),128),source=requireText(input.get("sourceId"),200);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!conversation.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!source.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
            return new Request(Kind.RUN_POST_REPLY_ORGANIZERS,world,conversation,source);
        }
        if("runActualOrganizer".equals(type)){
            if(!(input.get("kind") instanceof String kind)||!java.util.Set.of("summary","memory","contact").contains(kind))throw invalid();
            boolean contact="contact".equals(kind);
            if(!input.keySet().equals(contact?java.util.Set.of("type","kind","worldId"):java.util.Set.of("type","kind","worldId","conversationId","instanceId")))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=contact?null:requireText(input.get("conversationId"),200),actor=contact?null:requireText(input.get("instanceId"),200);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!contact&&(!conversation.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}")||!actor.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}")))throw invalid();
            return new Request(Kind.RUN_ACTUAL_ORGANIZER,world,conversation,kind,null,actor);
        }
        if("listDueDeferredScopes".equals(type)){
            if(input.keySet().equals(java.util.Set.of("type")))return new Request(Kind.LIST_DUE_DEFERRED_SCOPES,null,null,null);
            if(!input.keySet().equals(java.util.Set.of("type","cursorWorldId","cursorConversationId")))throw invalid();
            String world=requireText(input.get("cursorWorldId"),128),conversation=requireText(input.get("cursorConversationId"),128);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!conversation.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))throw invalid();
            return new Request(Kind.LIST_DUE_DEFERRED_SCOPES,world,conversation,null);
        }
        // Only a signed first-generation native session may dispatch these.
        // No renderer preset data, SQL, owner, time or identifiers accepted.
        if(type instanceof String&&java.util.Set.of("previewCandidateEvent","confirmCandidateEvent","cancelCandidateEvent","inspectCandidateEventOutcome").contains(type)){
            boolean preview="previewCandidateEvent".equals(type),outcome="inspectCandidateEventOutcome".equals(type);
            var keys=preview||outcome?java.util.Set.of("type","worldId","eventId","mode","revision"):
                java.util.Set.of("type","worldId","eventId","mode","ticket");
            if(!input.keySet().equals(keys)||!"god".equals(input.get("mode")))throw invalid();
            String world=requireText(input.get("worldId"),128),event=requireText(input.get("eventId"),200);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!event.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
            if(preview||outcome){
                long revision=roleControlRevision(input.get("revision"));if(revision<1||revision>=9007199254740991L)throw invalid();
                return new Request(preview?Kind.PREVIEW_CANDIDATE_EVENT:Kind.INSPECT_CANDIDATE_EVENT_OUTCOME,world,event,"god",null,null,revision);
            }
            String key=requireText(input.get("ticket"),36);
            if(!key.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw invalid();
            return new Request("confirmCandidateEvent".equals(type)?Kind.CONFIRM_CANDIDATE_EVENT:Kind.CANCEL_CANDIDATE_EVENT,world,event,key);
        }
        if("inspectWorldEventReviewOutcome".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId","eventId","ticket","rootRevision","correction","mode"))||!"god".equals(input.get("mode")))throw invalid();
            String world=requireText(input.get("worldId"),128),event=requireText(input.get("eventId"),200),key=requireText(input.get("ticket"),36);
            long revision=roleControlRevision(input.get("rootRevision"));
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!event.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}")
                ||!key.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")||revision<1||revision>=9007199254740991L
                ||!(input.get("correction") instanceof Boolean correction))throw invalid();
            return new Request(Kind.INSPECT_WORLD_EVENT_REVIEW_OUTCOME,world,event,key,correction?"correct":"revoke",null,revision);
        }
        if(type instanceof String&&java.util.Set.of("previewWorldEventReview","nextWorldEventReview","confirmWorldEventReview","cancelWorldEventReview").contains(type)){
            boolean preview="previewWorldEventReview".equals(type),confirm="confirmWorldEventReview".equals(type);
            var keys=new java.util.HashSet<String>(java.util.Set.of("type","worldId","eventId","mode"));
            if(!preview)keys.add("ticket");
            if(confirm&&input.containsKey("decision"))keys.add("decision");
            if(confirm&&input.containsKey("summary"))keys.add("summary");
            if(!input.keySet().equals(keys)||!"god".equals(input.get("mode")))throw invalid();
            String world=requireText(input.get("worldId"),128),event=requireText(input.get("eventId"),200);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!event.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
            if(preview)return new Request(Kind.PREVIEW_WORLD_EVENT_REVIEW,world,event,"god");
            String key=requireText(input.get("ticket"),36);
            if(!key.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw invalid();
            String decision=null,summary=null;
            if(confirm&&input.containsKey("decision")){
                decision=requireText(input.get("decision"),24);
                if(!java.util.Set.of("keep-independent","mark-needs-review").contains(decision))throw invalid();
            }
            if(confirm&&input.containsKey("summary")){
                summary=requireText(input.get("summary"),2000);
                if(!summary.equals(summary.trim())||summary.indexOf(0)>=0||summary.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw invalid();
            }
            return new Request(confirm?Kind.CONFIRM_WORLD_EVENT_REVIEW:"nextWorldEventReview".equals(type)?Kind.NEXT_WORLD_EVENT_REVIEW:Kind.CANCEL_WORLD_EVENT_REVIEW,
                world,event,key,decision,summary);
        }
        if(type instanceof String&&java.util.Set.of("listWorldActivity","inspectPrivateActivityScene","inspectGroupActivityLink").contains(type)){
            boolean list="listWorldActivity".equals(type),privateScene="inspectPrivateActivityScene".equals(type);
            var keys=list?(input.containsKey("before")?java.util.Set.of("type","worldId","mode","before"):java.util.Set.of("type","worldId","mode")):
                    java.util.Set.of("type","worldId","mode","eventId");
            if(!input.keySet().equals(keys))throw invalid();
            String world=requireText(input.get("worldId"),128),mode=requireText(input.get("mode"),8);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!java.util.Set.of("ordinary","god").contains(mode))throw invalid();
            if(list){
                String before=null;
                if(input.containsKey("before")){
                    Object raw=input.get("before");if(!(raw instanceof Number n))throw invalid();
                    long value=n.longValue();if(value<0||value>9007199254740991L||n.doubleValue()!=value)throw invalid();before=Long.toString(value);
                }
                return new Request(Kind.LIST_WORLD_ACTIVITY,world,null,mode,before);
            }
            String event=requireText(input.get("eventId"),200);
            if(!"god".equals(mode)||!event.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
            return new Request(privateScene?Kind.INSPECT_PRIVATE_ACTIVITY_SCENE:Kind.INSPECT_GROUP_ACTIVITY_LINK,world,event,mode);
        }
        if("advanceManualWindow".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId","worldRevision","watermark")))throw invalid();
            String world=requireText(input.get("worldId"),128);
            long rev=roleControlRevision(input.get("worldRevision"));
            Object rawWatermark=input.get("watermark");
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||rev<1||!(rawWatermark instanceof Number n))throw invalid();
            long watermark=n.longValue();if(watermark<0||watermark>9007199254740991L||n.doubleValue()!=watermark)throw invalid();
            return new Request(Kind.ADVANCE_MANUAL_WINDOW,world,null,Long.toString(watermark),null,null,rev);
        }
        if("inspectWorldPolicy".equals(type)||"setWorldPolicy".equals(type)){
            boolean set="setWorldPolicy".equals(type);
            if(!input.keySet().equals(set?java.util.Set.of("type","worldId","worldRevision","policyRevision","dailyDialogueLimit","maxCatchUpHours","freedom","quietStartMinute","quietEndMinute","socialChannel"):java.util.Set.of("type","worldId")))throw invalid();
            String world=requireText(input.get("worldId"),128);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))throw invalid();
            if(!set)return new Request(Kind.INSPECT_WORLD_POLICY,world,null,null);
            long wr=roleControlRevision(input.get("worldRevision")),pr=roleControlRevision(input.get("policyRevision"));
            long daily=roleControlRevision(input.get("dailyDialogueLimit")),catchup=roleControlRevision(input.get("maxCatchUpHours")),
                    quietStart=roleControlRevision(input.get("quietStartMinute")),quietEnd=roleControlRevision(input.get("quietEndMinute"));
            String freedom=requireText(input.get("freedom"),12),channel=requireText(input.get("socialChannel"),8);
            if(wr<1||pr<1||daily>4||catchup<1||catchup>24||quietStart>1439||quietEnd>1439
                    ||!java.util.Set.of("strict","standard","free","unrestricted").contains(freedom)||!java.util.Set.of("private","group").contains(channel))throw invalid();
            return new Request(Kind.SET_WORLD_POLICY,world,null,daily+","+catchup+","+quietStart+","+quietEnd+","+pr,null,freedom+","+channel,wr);
        }
        if(type instanceof String&&java.util.Set.of("listActorSchedules","inspectActorSchedule","createActorSchedule","editActorSchedule","deleteActorSchedule").contains(type)){
            boolean list="listActorSchedules".equals(type),inspect="inspectActorSchedule".equals(type),create="createActorSchedule".equals(type),delete="deleteActorSchedule".equals(type);
            var keys=new java.util.HashSet<String>(java.util.Set.of("type","worldId","actorId"));
            if(list){if(input.containsKey("cursor"))keys.add("cursor");}
            else if(inspect)keys.add("scheduleId");
            else{
                keys.add("worldRevision");
                if(!create)keys.addAll(java.util.Set.of("scheduleId","scheduleRevision"));
                if(!delete)keys.addAll(java.util.Set.of("daysMask","startMinute","endMinute","location","activity","resting"));
            }
            if(!input.keySet().equals(keys))throw invalid();
            String world=requireText(input.get("worldId"),128),actor=requireText(input.get("actorId"),128);
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||!actor.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))throw invalid();
            if(list){
                String cursor=input.containsKey("cursor")?requireText(input.get("cursor"),200):null;
                if(cursor!=null&&!cursor.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
                return new Request(Kind.LIST_ACTOR_SCHEDULES,world,actor,null,cursor);
            }
            if(inspect){
                String id=requireText(input.get("scheduleId"),200);
                if(!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
                return new Request(Kind.INSPECT_ACTOR_SCHEDULE,world,actor,null,id);
            }
            long wr=roleControlRevision(input.get("worldRevision")),sr=create?0:roleControlRevision(input.get("scheduleRevision"));
            if(wr<1||!create&&sr<1)throw invalid();
            String id=create?null:requireText(input.get("scheduleId"),200);
            if(id!=null&&!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
            if(delete)return new Request(Kind.DELETE_ACTOR_SCHEDULE,world,actor,Long.toString(sr),id,null,wr);
            long days=roleControlRevision(input.get("daysMask")),start=roleControlRevision(input.get("startMinute")),end=roleControlRevision(input.get("endMinute"));
            if(days<1||days>127||start>=1440||end<=start||end>1440||!(input.get("resting") instanceof Boolean resting))throw invalid();
            String location=requireText(input.get("location"),200),activity=requireText(input.get("activity"),200);
            for(String field:new String[]{location,activity})if(field.indexOf(0)>=0||field.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw invalid();
            String packed=days+","+start+","+end+","+(resting?1:0)+","+sr;
            return new Request(create?Kind.CREATE_ACTOR_SCHEDULE:Kind.EDIT_ACTOR_SCHEDULE,world,actor,packed,id,location+'\0'+activity,wr);
        }
        if(type instanceof String&&java.util.Set.of("inspectWorldActivity","inspectActorActivity","setWorldActivity","setActorActivity").contains(type)){
            boolean actor="inspectActorActivity".equals(type)||"setActorActivity".equals(type);
            boolean set="setWorldActivity".equals(type)||"setActorActivity".equals(type);
            var keys=actor?(set?java.util.Set.of("type","worldId","actorId","worldRevision","actorRevision","autonomyEnabled","proactiveEnabled"):
                    java.util.Set.of("type","worldId","actorId")):(set?java.util.Set.of("type","worldId","worldRevision","autonomyEnabled","proactiveEnabled","notificationsEnabled"):
                    java.util.Set.of("type","worldId"));
            if(!input.keySet().equals(keys))throw invalid();
            String world=requireText(input.get("worldId"),128),id=actor?requireText(input.get("actorId"),128):null;
            if(!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")||(actor&&!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")))throw invalid();
            if(!set)return new Request(actor?Kind.INSPECT_ACTOR_ACTIVITY:Kind.INSPECT_WORLD_ACTIVITY,world,id,null);
            long worldRevision=roleControlRevision(input.get("worldRevision")),actorRevision=actor?roleControlRevision(input.get("actorRevision")):0;
            if(worldRevision<1||(actor&&actorRevision<1)||!(input.get("autonomyEnabled") instanceof Boolean autonomy)
                    ||!(input.get("proactiveEnabled") instanceof Boolean proactive))throw invalid();
            String flags=(autonomy?"1":"0")+(proactive?"1":"0");
            if(!actor){if(!(input.get("notificationsEnabled") instanceof Boolean notifications))throw invalid();flags+=notifications?"1":"0";}
            return new Request(actor?Kind.SET_ACTOR_ACTIVITY:Kind.SET_WORLD_ACTIVITY,world,id,flags,null,actor?Long.toString(actorRevision):null,worldRevision);
        }
        if("inspectDefaultPreset".equals(type)||"initializeDefaultPreset".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type")))throw invalid();
            return new Request("inspectDefaultPreset".equals(type)?Kind.INSPECT_DEFAULT_PRESET:Kind.INITIALIZE_DEFAULT_PRESET,null,null,null);
        }
        if("prepareLifeReminder".equals(type)||"recordLifeReminderAttempt".equals(type)||"finishLifeReminder".equals(type)){
            boolean prepare="prepareLifeReminder".equals(type),record="recordLifeReminderAttempt".equals(type);
            if(!input.keySet().equals(prepare?java.util.Set.of("type","moduleId"):
                    java.util.Set.of("type","moduleId","ticket",record?"attemptJson":"selection")))throw invalid();
            String module=requireText(input.get("moduleId"),16);
            if(!java.util.Set.of("mood","weight","savings").contains(module))throw invalid();
            if(prepare)return new Request(Kind.PREPARE_LIFE_REMINDER,null,null,module);
            String ticket=requireText(input.get("ticket"),36);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            String payload=requireText(input.get(record?"attemptJson":"selection"),record?2048:1);
            if(!record&&!payload.matches("[123]"))throw invalid();
            return new Request(record?Kind.RECORD_LIFE_REMINDER_ATTEMPT:Kind.FINISH_LIFE_REMINDER,null,null,module,ticket,payload);
        }
        if("verifyLifeReminderDispatch".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","moduleId","ticket","attemptId")))throw invalid();
            String module=requireText(input.get("moduleId"),16);
            if(!java.util.Set.of("mood","weight","savings").contains(module))throw invalid();
            String ticket=requireText(input.get("ticket"),36),attempt=requireText(input.get("attemptId"),44);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ||!attempt.matches("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            return new Request(Kind.VERIFY_LIFE_REMINDER_DISPATCH,null,null,module,ticket,attempt);
        }
        if("verifyWeightInsightDispatch".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","moduleId","ticket","attemptId"))||!"weight".equals(input.get("moduleId")))throw invalid();
            String ticket=requireText(input.get("ticket"),36),attempt=requireText(input.get("attemptId"),44);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ||!attempt.matches("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            return new Request(Kind.VERIFY_WEIGHT_INSIGHT_DISPATCH,null,null,"weight",ticket,attempt);
        }
        if("prepareWeightInsight".equals(type)||"recordWeightInsightAttempt".equals(type)||"finishWeightInsight".equals(type)){
            boolean prepare="prepareWeightInsight".equals(type),record="recordWeightInsightAttempt".equals(type);
            if(!input.keySet().equals(prepare?java.util.Set.of("type","moduleId"):
                    java.util.Set.of("type","moduleId","ticket",record?"attemptJson":"responseContent"))||!"weight".equals(input.get("moduleId")))throw invalid();
            if(prepare)return new Request(Kind.PREPARE_WEIGHT_INSIGHT,null,null,"weight");
            String ticket=requireText(input.get("ticket"),36);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            String payload=requireText(input.get(record?"attemptJson":"responseContent"),record?2048:4000);
            if(payload.indexOf(0)>=0||payload.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw invalid();
            return new Request(record?Kind.RECORD_WEIGHT_INSIGHT_ATTEMPT:Kind.FINISH_WEIGHT_INSIGHT,null,null,"weight",ticket,payload);
        }
        if("verifyAdditionalLifeInsightDispatch".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","moduleId","ticket","attemptId"))||!isAdditionalInsightModule(input.get("moduleId")))throw invalid();
            String ticket=requireText(input.get("ticket"),36),attempt=requireText(input.get("attemptId"),44);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ||!attempt.matches("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            return new Request(Kind.VERIFY_ADDITIONAL_LIFE_INSIGHT_DISPATCH,null,null,(String)input.get("moduleId"),ticket,attempt);
        }
        if("prepareAdditionalLifeInsight".equals(type)||"recordAdditionalLifeInsightAttempt".equals(type)||"finishAdditionalLifeInsight".equals(type)){
            boolean prepare="prepareAdditionalLifeInsight".equals(type),record="recordAdditionalLifeInsightAttempt".equals(type);
            if(!input.keySet().equals(prepare?java.util.Set.of("type","moduleId"):
                    java.util.Set.of("type","moduleId","ticket",record?"attemptJson":"responseContent"))||!isAdditionalInsightModule(input.get("moduleId")))throw invalid();
            if(prepare)return new Request(Kind.PREPARE_ADDITIONAL_LIFE_INSIGHT,null,null,(String)input.get("moduleId"));
            String ticket=requireText(input.get("ticket"),36);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            String payload=requireText(input.get(record?"attemptJson":"responseContent"),record?2048:4000);
            if(payload.indexOf(0)>=0||payload.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw invalid();
            return new Request(record?Kind.RECORD_ADDITIONAL_LIFE_INSIGHT_ATTEMPT:Kind.FINISH_ADDITIONAL_LIFE_INSIGHT,null,null,(String)input.get("moduleId"),ticket,payload);
        }
        if("verifyRecurringLifeInsightDispatch".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","moduleId","ticket","attemptId"))||!isRecurringInsightModule(input.get("moduleId")))throw invalid();
            String ticket=requireText(input.get("ticket"),36),attempt=requireText(input.get("attemptId"),44);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ||!attempt.matches("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            return new Request(Kind.VERIFY_RECURRING_LIFE_INSIGHT_DISPATCH,null,null,(String)input.get("moduleId"),ticket,attempt);
        }
        if("prepareRecurringLifeInsight".equals(type)||"recordRecurringLifeInsightAttempt".equals(type)||"finishRecurringLifeInsight".equals(type)){
            boolean prepare="prepareRecurringLifeInsight".equals(type),record="recordRecurringLifeInsightAttempt".equals(type);
            if(!input.keySet().equals(prepare?java.util.Set.of("type","moduleId"):
                    java.util.Set.of("type","moduleId","ticket",record?"attemptJson":"responseContent"))||!isRecurringInsightModule(input.get("moduleId")))throw invalid();
            if(prepare)return new Request(Kind.PREPARE_RECURRING_LIFE_INSIGHT,null,null,(String)input.get("moduleId"));
            String ticket=requireText(input.get("ticket"),36);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            String payload=requireText(input.get(record?"attemptJson":"responseContent"),record?2048:4000);
            if(payload.indexOf(0)>=0||payload.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw invalid();
            return new Request(record?Kind.RECORD_RECURRING_LIFE_INSIGHT_ATTEMPT:Kind.FINISH_RECURRING_LIFE_INSIGHT,null,null,(String)input.get("moduleId"),ticket,payload);
        }
        if("verifyAggregateLifeInsightDispatch".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","moduleId","ticket","attemptId"))||!isAggregateInsightModule(input.get("moduleId")))throw invalid();
            String ticket=requireText(input.get("ticket"),36),attempt=requireText(input.get("attemptId"),44);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ||!attempt.matches("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            return new Request(Kind.VERIFY_AGGREGATE_LIFE_INSIGHT_DISPATCH,null,null,(String)input.get("moduleId"),ticket,attempt);
        }
        if("prepareAggregateLifeInsight".equals(type)||"recordAggregateLifeInsightAttempt".equals(type)||"finishAggregateLifeInsight".equals(type)){
            boolean prepare="prepareAggregateLifeInsight".equals(type),record="recordAggregateLifeInsightAttempt".equals(type);
            if(!input.keySet().equals(prepare?java.util.Set.of("type","moduleId"):
                    java.util.Set.of("type","moduleId","ticket",record?"attemptJson":"responseContent"))||!isAggregateInsightModule(input.get("moduleId")))throw invalid();
            if(prepare)return new Request(Kind.PREPARE_AGGREGATE_LIFE_INSIGHT,null,null,(String)input.get("moduleId"));
            String ticket=requireText(input.get("ticket"),36);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            String payload=requireText(input.get(record?"attemptJson":"responseContent"),record?2048:4000);
            if(payload.indexOf(0)>=0||payload.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw invalid();
            return new Request(record?Kind.RECORD_AGGREGATE_LIFE_INSIGHT_ATTEMPT:Kind.FINISH_AGGREGATE_LIFE_INSIGHT,null,null,(String)input.get("moduleId"),ticket,payload);
        }
        if("setLifeBinding".equals(type)){
            Object mode=input.get("selection");boolean actor="actor".equals(mode);
            if(!input.keySet().equals(actor?java.util.Set.of("type","moduleId","bindingRevision","selection","worldId","instanceId"):
                    java.util.Set.of("type","moduleId","bindingRevision","selection"))||!isLifeModule(input.get("moduleId"))||
                    (!actor&&!"inherit".equals(mode)&&!"none".equals(mode)))throw invalid();
            long revision=roleControlRevision(input.get("bindingRevision"));
            return new Request(Kind.SET_LIFE_BINDING,actor?cardId(input.get("worldId")):null,actor?cardId(input.get("instanceId")):null,
                    (String)input.get("moduleId"),(String)mode,null,revision);
        }
        if("setLifeGrant".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","moduleId","bindingRevision","grantRevision","read","remember","share"))
                    ||!isLifeModule(input.get("moduleId"))||!(input.get("read") instanceof Boolean read)
                    ||!(input.get("remember") instanceof Boolean remember)||!(input.get("share") instanceof Boolean share))throw invalid();
            long binding=roleControlRevision(input.get("bindingRevision")),grant=roleControlRevision(input.get("grantRevision"));
            return new Request(Kind.SET_LIFE_GRANT,null,null,(String)input.get("moduleId"),(read?"1":"0")+(remember?"1":"0")+(share?"1":"0"),Long.toString(grant),binding);
        }
        if("runProductRuleWorld".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId")))throw invalid();
            return new Request(Kind.RUN_PRODUCT_RULE_WORLD,requireText(input.get("worldId"),128),null,null);
        }
        if("runProductLifeInsight".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","moduleId"))||!isLifeModule(input.get("moduleId")))throw invalid();
            return new Request(Kind.RUN_PRODUCT_LIFE_INSIGHT,null,null,(String)input.get("moduleId"));
        }
        if("inspectUsageTotals".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type")))throw invalid();
            return new Request(Kind.INSPECT_USAGE_TOTALS,null,null,null);
        }
        if("inspectLifeBinding".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","moduleId"))||!isLifeModule(input.get("moduleId")))throw invalid();
            return new Request(Kind.INSPECT_LIFE_BINDING,null,null,(String)input.get("moduleId"));
        }
        if("inspectGroupLimits".equals(type)||"setGroupLimits".equals(type)){
            boolean inspect="inspectGroupLimits".equals(type);
            if(!input.keySet().equals(inspect?java.util.Set.of("type","worldId","conversationId"):
                    java.util.Set.of("type","worldId","conversationId","expectedRevision","maxSpeakers","maxMessages")))throw invalid();
            String world=cardId(input.get("worldId")),conversation=cardId(input.get("conversationId"));
            if(world.length()>128||conversation.length()>128)throw invalid();
            if(inspect)return new Request(Kind.INSPECT_GROUP_LIMITS,world,conversation,null);
            long revision=roleControlRevision(input.get("expectedRevision")),speakers=roleControlRevision(input.get("maxSpeakers")),messages=roleControlRevision(input.get("maxMessages"));
            if(revision<1||revision>=9007199254740991L||speakers<1||speakers>8||messages<speakers||messages>32)throw invalid();
            return new Request(Kind.SET_GROUP_LIMITS,world,conversation,Long.toString(speakers),null,Long.toString(messages),revision);
        }
        if("inspectMessageRevision".equals(type)||"reviseMessage".equals(type)||"deleteMessage".equals(type)){
            boolean inspect="inspectMessageRevision".equals(type), deleted="deleteMessage".equals(type);
            var keys=new java.util.HashSet<>(java.util.Set.of("type","worldId","conversationId","messageId"));
            if(!inspect)keys.add("expectedRevision");
            if(!inspect&&!deleted)keys.add("content");
            if(!input.keySet().equals(keys))throw invalid();
            String world=cardId(input.get("worldId")),conversation=cardId(input.get("conversationId")),message=cardId(input.get("messageId"));
            long revision=0;
            if(!inspect){
                if(!(input.get("expectedRevision") instanceof Number n))throw invalid();
                revision=n.longValue();
                if(revision<1||revision>=9007199254740991L||n.doubleValue()!=(double)revision)throw invalid();
            }
            String content=inspect||deleted?"":requireText(input.get("content"),4000);
            if(content.indexOf(0)>=0||content.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw invalid();
            return new Request(inspect?Kind.INSPECT_MESSAGE_REVISION:deleted?Kind.DELETE_MESSAGE:Kind.REVISE_MESSAGE,
                    world,conversation,message,null,content,revision);
        }
        if("listActors".equals(type)){
            boolean paged=input.containsKey("cursor");
            if(!input.keySet().equals(paged?java.util.Set.of("type","worldId","cursor"):java.util.Set.of("type","worldId")))throw invalid();
            return new Request(Kind.LIST_ACTORS,requireText(input.get("worldId"),128),null,null,paged?cardId(input.get("cursor")):null);
        }
        if("createGroup".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId","title","actorIds")))throw invalid();
            String joined=requireText(input.get("actorIds"),10049);
            parseActorIds(joined);
            return new Request(Kind.CREATE_GROUP,requireText(input.get("worldId"),128),null,requireText(input.get("title"),200),null,joined);
        }
        if("inspectConversationKind".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId","conversationId")))throw invalid();
            return new Request(Kind.INSPECT_CONVERSATION_KIND,requireText(input.get("worldId"),128),requireText(input.get("conversationId"),128),null);
        }
        if("listCards".equals(type)){
            boolean paged=input.containsKey("cursor");
            if(!input.keySet().equals(paged?java.util.Set.of("type","cursor"):java.util.Set.of("type")))throw invalid();
            return new Request(Kind.LIST_CARDS,null,null,null,paged?cardId(input.get("cursor")):null);
        }
        if("attachCard".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId","cardId","versionId")))throw invalid();
            // For this exact command only, text carries card ID and payload carries version ID.
            return new Request(Kind.ATTACH_CARD,requireText(input.get("worldId"),128),null,
                    cardId(input.get("cardId")),null,cardId(input.get("versionId")));
        }
        if("createWorld".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","title")))throw invalid();
            return new Request(Kind.CREATE_WORLD,null,null,requireText(input.get("title"),200));
        }
        if ("inspectWorldTitle".equals(type)||"inspectConversationTitle".equals(type)
                ||"renameWorld".equals(type)||"renameConversation".equals(type)) {
            boolean worldOnly="inspectWorldTitle".equals(type)||"renameWorld".equals(type);
            boolean rename="renameWorld".equals(type)||"renameConversation".equals(type);
            var keys=new java.util.HashSet<>(java.util.Set.of("type","worldId"));
            if(!worldOnly)keys.add("conversationId");
            if(rename){keys.add("title");keys.add("expectedRevision");}
            if(!input.keySet().equals(keys))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=worldOnly?null:requireText(input.get("conversationId"),128);
            long revision=0;
            if(rename){
                // JSON numbers only; reject losses from double rounding and fractional coercion.
                Object rawRevision=input.get("expectedRevision");
                if(!(rawRevision instanceof Number n))throw invalid();
                revision=n.longValue();
                if(revision<1||revision>=9007199254740991L||n.doubleValue()!=(double)revision)throw invalid();
            }
            return new Request(rename?(worldOnly?Kind.RENAME_WORLD:Kind.RENAME_CONVERSATION):
                    (worldOnly?Kind.INSPECT_WORLD_TITLE:Kind.INSPECT_CONVERSATION_TITLE),world,conversation,
                    rename?requireText(input.get("title"),200):null,null,null,revision);
        }
        if ("listWorlds".equals(type) || "listConversations".equals(type)) {
            boolean worlds = "listWorlds".equals(type);
            boolean paged = input.containsKey("cursor");
            var expected = worlds ? (paged ? java.util.Set.of("type", "cursor") : java.util.Set.of("type"))
                    : (paged ? java.util.Set.of("type", "worldId", "cursor") : java.util.Set.of("type", "worldId"));
            if (!input.keySet().equals(expected)) throw invalid();
            String world = worlds ? null : requireText(input.get("worldId"), 128);
            String cursor = paged ? requireText(input.get("cursor"), 128) : null;
            return new Request(worlds ? Kind.LIST_WORLDS : Kind.LIST_CONVERSATIONS, world, null, null, cursor);
        }
        if("inspectReplyTiming".equals(type)||"setReplyTiming".equals(type)||"sendConfiguredMessage".equals(type)){
            boolean inspect="inspectReplyTiming".equals(type),send="sendConfiguredMessage".equals(type);
            if(!input.keySet().equals(inspect?java.util.Set.of("type","worldId","conversationId"):
                    send?java.util.Set.of("type","worldId","conversationId","text"):
                      java.util.Set.of("type","worldId","conversationId","expectedRevision","enabled","waitMs")))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=requireText(input.get("conversationId"),128);
            if(inspect)return new Request(Kind.INSPECT_REPLY_TIMING,world,conversation,null);
            if(send)return new Request(Kind.SEND_CONFIGURED_MESSAGE,world,conversation,requireText(input.get("text"),8000));
            long revision=roleControlRevision(input.get("expectedRevision"));
            Object flag=input.get("enabled"),raw=input.get("waitMs");
            if(revision<1||!(flag instanceof Boolean enabled)||!(raw instanceof Number n)||n.doubleValue()!=n.longValue()||n.longValue()<1000||n.longValue()>30000)throw invalid();
            return new Request(Kind.SET_REPLY_TIMING,world,conversation,enabled?"1":"0",null,Long.toString(n.longValue()),revision);
        }
        if(type instanceof String&&java.util.Set.of("sendDeferredMessage","inspectDeferredReply","cancelDeferredReply","prepareDeferredFullReply","prepareImmediateDeferredReply","finishDeferredFailure","prepareDeferredGroupReply","prepareImmediateDeferredGroupReply","finishDeferredGroupFailure").contains(type)){
            boolean send="sendDeferredMessage".equals(type), inspect="inspectDeferredReply".equals(type),
                    fail="finishDeferredFailure".equals(type)||"finishDeferredGroupFailure".equals(type);
            var keys=send?java.util.Set.of("type","worldId","conversationId","text","delayMs"):
                    inspect?java.util.Set.of("type","worldId","conversationId"):
                    java.util.Set.of("type","worldId","conversationId",fail?"ticket":"sourceId");
            if(!input.keySet().equals(keys))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=requireText(input.get("conversationId"),128);
            if(send){
                Object raw=input.get("delayMs");if(!(raw instanceof Number n)||n.doubleValue()!=n.longValue()||n.longValue()<1000||n.longValue()>30000)throw invalid();
                return new Request(Kind.SEND_DEFERRED_MESSAGE,world,conversation,requireText(input.get("text"),8000),null,null,n.longValue());
            }
            if(inspect)return new Request(Kind.INSPECT_DEFERRED_REPLY,world,conversation,null);
            String value=requireText(input.get(fail?"ticket":"sourceId"),fail?36:128);
            if(fail&&!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            Kind kind=switch((String)type){
                case "finishDeferredFailure" -> Kind.FINISH_DEFERRED_FAILURE;
                case "finishDeferredGroupFailure" -> Kind.FINISH_DEFERRED_GROUP_FAILURE;
                case "cancelDeferredReply" -> Kind.CANCEL_DEFERRED_REPLY;
                case "prepareImmediateDeferredReply" -> Kind.PREPARE_IMMEDIATE_DEFERRED_REPLY;
                case "prepareDeferredFullReply" -> Kind.PREPARE_DEFERRED_FULL_REPLY;
                case "prepareDeferredGroupReply" -> Kind.PREPARE_DEFERRED_GROUP_REPLY;
                case "prepareImmediateDeferredGroupReply" -> Kind.PREPARE_IMMEDIATE_DEFERRED_GROUP_REPLY;
                default -> throw invalid();
            };
            return new Request(kind,world,conversation,value);
        }
        if("readNativeReplyProviderRuntime".equals(type)||"dispatchNativeReplyProviderFixture".equals(type)
                ||"readConfiguredNativeReplyRuntime".equals(type)||"dispatchConfiguredNativeReplyProvider".equals(type)){
            boolean configured="readConfiguredNativeReplyRuntime".equals(type)||"dispatchConfiguredNativeReplyProvider".equals(type);
            boolean dispatch="dispatchNativeReplyProviderFixture".equals(type)||"dispatchConfiguredNativeReplyProvider".equals(type);
            if(!input.keySet().equals(dispatch?java.util.Set.of("type","worldId","conversationId","ticket","attemptId","bindingJson")
                    :java.util.Set.of("type","worldId","conversationId","ticket")))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=requireText(input.get("conversationId"),128);
            String ticket=requireText(input.get("ticket"),36);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            if(!dispatch)return new Request(configured?Kind.READ_CONFIGURED_NATIVE_REPLY_RUNTIME:Kind.READ_NATIVE_REPLY_PROVIDER_RUNTIME,world,conversation,ticket);
            String attempt=requireText(input.get("attemptId"),44),binding=requireText(input.get("bindingJson"),1024);
            if(!attempt.matches("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            return new Request(configured?Kind.DISPATCH_CONFIGURED_NATIVE_REPLY_PROVIDER:Kind.DISPATCH_NATIVE_REPLY_PROVIDER_FIXTURE,world,conversation,ticket,attempt,binding);
        }
        if("verifyFullReplyDispatch".equals(type)||"verifyGroupReplyDispatch".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type","worldId","conversationId","ticket","attemptId")))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=requireText(input.get("conversationId"),128);
            String ticket=requireText(input.get("ticket"),36),attempt=requireText(input.get("attemptId"),44);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ||!attempt.matches("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            return new Request("verifyGroupReplyDispatch".equals(type)?Kind.VERIFY_GROUP_REPLY_DISPATCH:Kind.VERIFY_FULL_REPLY_DISPATCH,world,conversation,ticket,null,attempt);
        }
        if ("prepareFullReply".equals(type) || "recordFullReplyAttempt".equals(type) || "commitFullReply".equals(type)
                ||"prepareGroupReply".equals(type)||"recordGroupReplyAttempt".equals(type)||"commitGroupReply".equals(type)) {
            boolean group="prepareGroupReply".equals(type)||"recordGroupReplyAttempt".equals(type)||"commitGroupReply".equals(type);
            boolean preparing="prepareFullReply".equals(type)||"prepareGroupReply".equals(type);
            boolean attempt="recordFullReplyAttempt".equals(type)||"recordGroupReplyAttempt".equals(type);
            var expected=preparing?java.util.Set.of("type","worldId","conversationId","sourceId"):
                    java.util.Set.of("type","worldId","conversationId","ticket",attempt?"attemptJson":"responseContent");
            if(!input.keySet().equals(expected))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=requireText(input.get("conversationId"),128);
            if(preparing)return new Request(group?Kind.PREPARE_GROUP_REPLY:Kind.PREPARE_FULL_REPLY,world,conversation,requireText(input.get("sourceId"),128));
            String ticket=requireText(input.get("ticket"),36);
            if(!ticket.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
            String payload=requireText(input.get(attempt?"attemptJson":"responseContent"),attempt?2048:4000);
            return new Request(group?(attempt?Kind.RECORD_GROUP_REPLY_ATTEMPT:Kind.COMMIT_GROUP_REPLY):(attempt?Kind.RECORD_FULL_REPLY_ATTEMPT:Kind.COMMIT_FULL_REPLY),world,conversation,ticket,null,payload);
        }
        if ("prepareSyntheticReply".equals(type) || "commitSyntheticReply".equals(type)) {
            boolean prepare = "prepareSyntheticReply".equals(type);
            String payload = prepare ? "sourceId" : "ticket";
            if (!input.keySet().equals(java.util.Set.of("type","worldId","conversationId",payload))) throw invalid();
            String world = requireText(input.get("worldId"),128);
            String conversation = requireText(input.get("conversationId"),128);
            String value = requireText(input.get(payload),128);
            if (!prepare && !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid();
            return new Request(prepare ? Kind.PREPARE_SYNTHETIC_REPLY : Kind.COMMIT_SYNTHETIC_REPLY,world,conversation,value);
        }
        if("inspectPendingSourceSend".equals(type)){
            if(!input.keySet().equals(java.util.Set.of("type")))throw invalid();
            return new Request(Kind.INSPECT_PENDING_SOURCE_SEND,null,null,null);
        }
        if ("prepareSourceSend".equals(type)||"commitSourceSend".equals(type)||"cancelSourceSend".equals(type)||"inspectSourceSend".equals(type)){
            boolean prepare="prepareSourceSend".equals(type),inspect="inspectSourceSend".equals(type);
            String payload=prepare?"text":inspect?"messageId":"ticket";
            if(!input.keySet().equals(java.util.Set.of("type","worldId","conversationId",payload)))throw invalid();
            String world=requireText(input.get("worldId"),128),conversation=requireText(input.get("conversationId"),128);
            String value=requireText(input.get(payload),prepare?4000:128);
            if(!prepare&&!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw invalid();
            Kind kind=prepare?Kind.PREPARE_SOURCE_SEND:inspect?Kind.INSPECT_SOURCE_SEND:
                "commitSourceSend".equals(type)?Kind.COMMIT_SOURCE_SEND:Kind.CANCEL_SOURCE_SEND;
            return new Request(kind,world,conversation,value);
        }
        if (!"readConversation".equals(type) && !"sendMessage".equals(type)) throw invalid();
        boolean read = "readConversation".equals(type);
        if (input.size() != (read ? 3 : 4)) throw invalid();
        String world = requireText(input.get("worldId"), 128);
        String conversation = requireText(input.get("conversationId"), 128);
        String text = read ? null : requireText(input.get("text"), 16_000);
        return new Request(read ? Kind.READ_CONVERSATION : Kind.SEND_MESSAGE, world, conversation, text);
    }

    static boolean isPreparedSourceSend(Request r){
        return r!=null&&java.util.Set.of(Kind.PREPARE_SOURCE_SEND,Kind.COMMIT_SOURCE_SEND,Kind.CANCEL_SOURCE_SEND,Kind.INSPECT_SOURCE_SEND,Kind.INSPECT_PENDING_SOURCE_SEND).contains(r.kind());
    }

    // Only the signed ordinary authenticated host dispatches these. Deliberately not a
    // generic isWriting command in migrated, restored, rotated or M2 sessions.
    static boolean isMemoryReview(Request r){return r!=null&&java.util.Set.of(Kind.LIST_MEMORY_CANDIDATES,Kind.INSPECT_MEMORY_CANDIDATE_OUTCOME,Kind.PREVIEW_MEMORY_CANDIDATE,Kind.NEXT_MEMORY_CANDIDATE,Kind.CONFIRM_MEMORY_CANDIDATE,Kind.CANCEL_MEMORY_CANDIDATE).contains(r.kind);}
    static boolean isCandidateEventReview(Request r){return r!=null&&java.util.Set.of(Kind.PREVIEW_CANDIDATE_EVENT,Kind.CONFIRM_CANDIDATE_EVENT,Kind.CANCEL_CANDIDATE_EVENT,Kind.INSPECT_CANDIDATE_EVENT_OUTCOME).contains(r.kind);}
    static boolean isWorldEventReview(Request r){return r!=null&&java.util.Set.of(Kind.PREVIEW_WORLD_EVENT_REVIEW,Kind.NEXT_WORLD_EVENT_REVIEW,Kind.CONFIRM_WORLD_EVENT_REVIEW,Kind.CANCEL_WORLD_EVENT_REVIEW,Kind.INSPECT_WORLD_EVENT_REVIEW_OUTCOME).contains(r.kind);}
    static boolean isWorldActivityView(Request r){return r!=null&&java.util.Set.of(Kind.LIST_WORLD_ACTIVITY,Kind.INSPECT_PRIVATE_ACTIVITY_SCENE,Kind.INSPECT_GROUP_ACTIVITY_LINK).contains(r.kind);}
    static boolean isWorldPolicyControl(Request r){return r!=null&&(r.kind==Kind.INSPECT_WORLD_POLICY||r.kind==Kind.SET_WORLD_POLICY);}
    static boolean isScheduleControl(Request r){return r!=null&&java.util.Set.of(Kind.LIST_ACTOR_SCHEDULES,Kind.INSPECT_ACTOR_SCHEDULE,Kind.CREATE_ACTOR_SCHEDULE,Kind.EDIT_ACTOR_SCHEDULE,Kind.DELETE_ACTOR_SCHEDULE).contains(r.kind);}
    static boolean isActivityControl(Request r){return r!=null&&java.util.Set.of(Kind.INSPECT_WORLD_ACTIVITY,Kind.INSPECT_ACTOR_ACTIVITY,Kind.SET_WORLD_ACTIVITY,Kind.SET_ACTOR_ACTIVITY).contains(r.kind);}
    static boolean isReplyTiming(Request r){return r!=null&&(r.kind==Kind.INSPECT_REPLY_TIMING||r.kind==Kind.SET_REPLY_TIMING||r.kind==Kind.SEND_CONFIGURED_MESSAGE);}
    static boolean isDeferredCommand(Request r){return r!=null&&java.util.Set.of(Kind.SEND_DEFERRED_MESSAGE,Kind.LIST_DUE_DEFERRED_SCOPES,Kind.INSPECT_DEFERRED_REPLY,
            Kind.CANCEL_DEFERRED_REPLY,Kind.PREPARE_DEFERRED_FULL_REPLY,Kind.PREPARE_IMMEDIATE_DEFERRED_REPLY,Kind.FINISH_DEFERRED_FAILURE,Kind.PREPARE_DEFERRED_GROUP_REPLY,Kind.PREPARE_IMMEDIATE_DEFERRED_GROUP_REPLY,Kind.FINISH_DEFERRED_GROUP_FAILURE).contains(r.kind);}
    static boolean isGroupLimits(Request r){return r!=null&&(r.kind==Kind.INSPECT_GROUP_LIMITS||r.kind==Kind.SET_GROUP_LIMITS);}
    static boolean isMessageRevision(Request r){return r!=null&&(r.kind==Kind.INSPECT_MESSAGE_REVISION
            ||r.kind==Kind.REVISE_MESSAGE||r.kind==Kind.DELETE_MESSAGE);}
    static boolean isLifeReminder(Request r){return r!=null&&(r.kind==Kind.PREPARE_LIFE_REMINDER||r.kind==Kind.RECORD_LIFE_REMINDER_ATTEMPT||r.kind==Kind.VERIFY_LIFE_REMINDER_DISPATCH||r.kind==Kind.FINISH_LIFE_REMINDER);}
    static boolean isWeightInsight(Request r){return r!=null&&(r.kind==Kind.PREPARE_WEIGHT_INSIGHT||r.kind==Kind.RECORD_WEIGHT_INSIGHT_ATTEMPT||r.kind==Kind.VERIFY_WEIGHT_INSIGHT_DISPATCH||r.kind==Kind.FINISH_WEIGHT_INSIGHT);}
    static boolean isAdditionalInsightModule(Object module){return "mood".equals(module)||"savings".equals(module);}
    static boolean isAdditionalLifeInsight(Request r){return r!=null&&(r.kind==Kind.PREPARE_ADDITIONAL_LIFE_INSIGHT||r.kind==Kind.RECORD_ADDITIONAL_LIFE_INSIGHT_ATTEMPT
        ||r.kind==Kind.VERIFY_ADDITIONAL_LIFE_INSIGHT_DISPATCH||r.kind==Kind.FINISH_ADDITIONAL_LIFE_INSIGHT);}
    static boolean isRecurringInsightModule(Object module){return "schedule".equals(module)||"todo".equals(module);}
    static boolean isRecurringLifeInsight(Request r){return r!=null&&(r.kind==Kind.PREPARE_RECURRING_LIFE_INSIGHT||r.kind==Kind.RECORD_RECURRING_LIFE_INSIGHT_ATTEMPT
        ||r.kind==Kind.VERIFY_RECURRING_LIFE_INSIGHT_DISPATCH||r.kind==Kind.FINISH_RECURRING_LIFE_INSIGHT);}
    static boolean isAggregateInsightModule(Object module){return "home".equals(module)||"reports".equals(module);}
    static boolean isAggregateLifeInsight(Request r){return r!=null&&(r.kind==Kind.PREPARE_AGGREGATE_LIFE_INSIGHT||r.kind==Kind.RECORD_AGGREGATE_LIFE_INSIGHT_ATTEMPT
        ||r.kind==Kind.VERIFY_AGGREGATE_LIFE_INSIGHT_DISPATCH||r.kind==Kind.FINISH_AGGREGATE_LIFE_INSIGHT);}
    private static long roleControlRevision(Object raw){
        if(!(raw instanceof Number value))throw invalid();long n=value.longValue();
        if(n<0||n>=9007199254740991L||value.doubleValue()!=n)throw invalid();return n;
    }
    static boolean isRoleControl(Request r){return r!=null&&(r.kind==Kind.SET_LIFE_BINDING||r.kind==Kind.SET_LIFE_GRANT);}
    static boolean isLifeCall(Request r){return isLifeReminder(r)||isWeightInsight(r)||isAdditionalLifeInsight(r)||isRecurringLifeInsight(r)||isAggregateLifeInsight(r);}
    static boolean isProviderUiFixture(Request r){return r!=null&&(r.kind==Kind.READ_NATIVE_REPLY_PROVIDER_RUNTIME
        ||r.kind==Kind.DISPATCH_NATIVE_REPLY_PROVIDER_FIXTURE);}
    static boolean isConfiguredProductProvider(Request r){return r!=null&&(r.kind==Kind.READ_CONFIGURED_NATIVE_REPLY_RUNTIME||r.kind==Kind.DISPATCH_CONFIGURED_NATIVE_REPLY_PROVIDER);}
    static boolean isGroupReply(Request r){return r!=null&&(r.kind==Kind.PREPARE_GROUP_REPLY||r.kind==Kind.RECORD_GROUP_REPLY_ATTEMPT||r.kind==Kind.VERIFY_GROUP_REPLY_DISPATCH||r.kind==Kind.COMMIT_GROUP_REPLY);}
    static boolean isDirectoryRename(Request r){return r!=null&&(r.kind==Kind.RENAME_WORLD||r.kind==Kind.RENAME_CONVERSATION);}
    static boolean isDirectoryInspect(Request r){return r!=null&&(r.kind==Kind.INSPECT_WORLD_TITLE||r.kind==Kind.INSPECT_CONVERSATION_TITLE);}
    static boolean isDirectoryMutation(Request r){return r!=null&&(r.kind==Kind.CREATE_WORLD||r.kind==Kind.ATTACH_CARD||r.kind==Kind.CREATE_GROUP||isDirectoryRename(r));}
    static boolean isWriting(Request r){return r!=null&&(r.kind==Kind.SEND_MESSAGE||isDirectoryMutation(r));}
    static java.util.List<String> parseActorIds(String joined){
        if(joined==null||joined.length()>10049)throw invalid();
        var ids=java.util.Arrays.asList(joined.split(",",-1));
        if(ids.size()<2||ids.size()>50||new java.util.HashSet<>(ids).size()!=ids.size())throw invalid();
        for(String id:ids)cardId(id);
        return java.util.List.copyOf(ids);
    }
    static boolean isLifeModule(Object module){
        return module instanceof String s&&java.util.Set.of("home","mood","weight","savings","schedule","todo","reports").contains(s);
    }
    private static String cardId(Object value){
        String id=requireText(value,200);
        if(!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw invalid();
        return id;
    }
    static String requireText(Object value, int maxUnits) {
        if (!(value instanceof String text) || text.isEmpty() || text.length() > maxUnits) throw invalid();
        // Match the renderer's blank check without trimming or rewriting a scope ID.
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!(c >= '\t' && c <= '\r' || c == ' ' || c == '\u00a0' || c == '\u1680'
                    || c >= '\u2000' && c <= '\u200a' || c == 0x2028 || c == 0x2029
                    || c == '\u202f' || c == '\u205f' || c == '\u3000' || c == '\ufeff')) return text;
        }
        throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("P7_NATIVE_CHAT_COMMAND_INVALID");
    }
}

