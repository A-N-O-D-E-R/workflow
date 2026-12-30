package com.anode.workflow.mapper;

import com.anode.workflow.entities.sla.FutureMilestones;
import com.anode.workflow.entities.sla.Milestone.ClockStartOption;
import com.anode.workflow.entities.sla.Milestone.Setup;
import com.anode.workflow.entities.sla.Milestone.SetupOption;
import com.anode.workflow.entities.sla.Milestone;
import java.text.DateFormat;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Slf4j
public class MilestoneMapper extends AbstractMapper {
    private static final DateFormat sdf = new SimpleDateFormat("yyyy-MMM-dd HH:mm:ss.SSS z");

    static {
        sdf.setTimeZone(TimeZone.getTimeZone("UTC")); // Set the time zone to UTC
    }

    public static ObjectNode toJson(List<Milestone> sla) {
        if (sla == null) {
            return null;
        }
        ObjectNode root = JSON.createObjectNode();
        ArrayNode milestones = root.putArray("milestones");
        for (Milestone milestone : sla) {
            ObjectNode m = milestones.addObject();
            putIfNotNull(m, "name", milestone.getName());
            if (milestone.getSetupOn() != null) {
                m.put("setup_on", milestone.getSetupOn().name());
            }
            if (milestone.getType() != null) {
                m.put("type", milestone.getType().name());
            }
            putIfNotNull(m, "work_basket_name", milestone.getWorkBasketName());
            putIfNotNull(m, "applied_at_age", milestone.getAppliedAtAge());
            if (milestone.getAppliedAtTimestamp() != null) {
                m.put("applied_at_ts", format(milestone.getAppliedAtTimestamp()));
            }
            if (milestone.getClockStarts() != null) {
                m.put("clock_starts", milestone.getClockStarts().name());
            }
            putIfNotNull(m, "action", milestone.getAction());
            putIfNotNull(m, "userdata", milestone.getUserData());

            List<FutureMilestones> further = milestone.getFurtherMilestones();
            if (further != null && !further.isEmpty()) {
                ArrayNode fms = m.putArray("further_milestones");
                for (FutureMilestones futureMilestones : further) {
                    ObjectNode f = fms.addObject();
                    if (futureMilestones.getAppliedAtTimestamp() != null) {
                        f.put("applied_at_ts", format(futureMilestones.getAppliedAtTimestamp()));
                    }
                    putIfNotNull(f, "applied_at_age", futureMilestones.getAppliedAtAge());
                    if (futureMilestones.getRepeat() != null) {
                        f.put("repeat", futureMilestones.getRepeat().intValue());
                    }
                    if (futureMilestones.getOffset() != null) {
                        f.put("offset", formatDuration(futureMilestones.getOffset()));
                    }
                }
            }
        }
        return root;
    }

    public static List<Milestone> toEntities(JsonNode document) {
        if (document == null) {
            return null;
        }
        List<Milestone> list = new ArrayList<>();
        for (JsonNode node : document.path("milestones")) {
            Milestone object = new Milestone();
            object.setName(text(node, "name"));
            object.setSetupOn(Setup.valueOf(text(node, "setup_on")));
            object.setType(SetupOption.valueOf(text(node, "type")));
            object.setWorkBasketName(text(node, "work_basket_name"));
            object.setAppliedAtAge(text(node, "applied_at_age"));
            String tsString = text(node, "applied_at_ts");
            if (tsString != null && !tsString.isBlank()) {
                object.setAppliedAtTimestamp(parseTimestamp(tsString));
            }
            object.setClockStarts(ClockStartOption.valueOf(text(node, "clock_starts")));
            object.setAction(text(node, "action"));
            object.setUserData(text(node, "userdata"));

            List<FutureMilestones> sublist = new ArrayList<>();
            for (JsonNode f : node.path("further_milestones")) {
                FutureMilestones futureMilestones = new FutureMilestones();
                String appliedAtTs = text(f, "applied_at_ts");
                if (appliedAtTs != null && !appliedAtTs.isBlank()) {
                    futureMilestones.setAppliedAtTimestamp(parseTimestamp(appliedAtTs));
                }
                futureMilestones.setAppliedAtAge(text(f, "applied_at_age"));
                String repeat = text(f, "repeat");
                futureMilestones.setRepeat(repeat == null ? null : Integer.valueOf(repeat));
                String offsetString = text(f, "offset");
                if (offsetString != null) {
                    futureMilestones.setOffset(parseDuration(offsetString));
                }
                sublist.add(futureMilestones);
            }
            if (!sublist.isEmpty()) {
                object.setFurtherMilestones(sublist);
            }
            list.add(object);
        }
        return list;
    }

    private static void putIfNotNull(ObjectNode node, String field, String value) {
        if (value != null) {
            node.put(field, value);
        }
    }

    private static String format(Date date) {
        synchronized (sdf) {
            return sdf.format(date);
        }
    }

    private static Date parseTimestamp(String ts) {
        try {
            synchronized (sdf) {
                return sdf.parse(ts);
            }
        } catch (ParseException e) {
            log.error("Unable to parse : " + ts, e);
            return null;
        }
    }

    public static String formatDuration(Duration duration) {
        long days = duration.toDays();
        long hours = duration.toHours() % 24; // Get hours within the 24-hour period
        long minutes = duration.toMinutes() % 60; // Get minutes within the hour
        return String.format("%d:%d:%d", days, hours, minutes);
    }

    public static Duration parseDuration(String durationString) {
        // Split the string by the colon ":"
        String[] parts = durationString.split(":");

        // Parse the parts (days, hours, and minutes)
        long days = Long.parseLong(parts[0]);
        long hours = Long.parseLong(parts[1]);
        long minutes = Long.parseLong(parts[2]);

        // Construct the Duration
        return Duration.ofDays(days).plusHours(hours).plusMinutes(minutes);
    }
}
