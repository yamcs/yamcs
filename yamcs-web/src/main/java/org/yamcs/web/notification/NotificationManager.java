package org.yamcs.web.notification;

import static org.yamcs.web.notification.Notification.createError;
import static org.yamcs.web.notification.Notification.createInProgress;
import static org.yamcs.web.notification.Notification.createInfo;
import static org.yamcs.web.notification.Notification.createSuccess;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

import org.yamcs.YamcsServerInstance;
import org.yamcs.activities.triggers.TriggerFiring;
import org.yamcs.activities.triggers.TriggerService;
import org.yamcs.management.ManagementListener;
import org.yamcs.management.ManagementService;
import org.yamcs.protobuf.ExecutionStatus;
import org.yamcs.security.SystemPrivilege;
import org.yamcs.security.User;
import org.yamcs.timeline.DefaultItemListener;
import org.yamcs.timeline.ItemListener;
import org.yamcs.timeline.TimelineActivity;
import org.yamcs.timeline.TimelineItem;
import org.yamcs.timeline.TimelineService;
import org.yamcs.utils.TimeEncoding;
import org.yamcs.web.api.NotificationInfo;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import io.netty.handler.codec.http.QueryStringEncoder;

/**
 * Keeps track of the last few notifications, at global scope
 */
public class NotificationManager {

    // Random ID, exposed to webapp, so that it can keep track of unread
    // notifications within the current runtime
    public static final String RUNTIME_ID = UUID.randomUUID().toString();

    private static final String TIMELINE_URL = "/timeline";
    private static final String TIMELINE_URL_C = "c";
    private static final String TIMELINE_URL_DATE = "date";

    private static final Predicate<User> TIMELINE_AUDIENCE = user -> user
            .hasSystemPrivilege(SystemPrivilege.ReadTimeline);

    private static final String TRIGGER_FIRINGS_URL = "/activities/trigger-firings";

    private static final Predicate<User> TRIGGER_AUDIENCE = user -> user
            .hasSystemPrivilege(SystemPrivilege.ReadActivityTriggers)
            || user.hasSystemPrivilege(SystemPrivilege.ControlActivityTriggers);

    private ConcurrentMap<String, ItemListener> itemListenersByInstance = new ConcurrentHashMap<>();
    private ConcurrentMap<String, Consumer<TriggerFiring>> firingListenersByInstance = new ConcurrentHashMap<>();

    // For now: not persisting this kind of information
    private Cache<String, Notification> tag2notification = CacheBuilder.newBuilder()
            .maximumSize(10)
            .build();

    private Set<NotificationListener> listeners = ConcurrentHashMap.newKeySet();

    public NotificationManager() {
        ManagementService.getInstance().addManagementListener(new ManagementListener() {
            @Override
            public void instanceStateChanged(YamcsServerInstance ysi) {
                switch (ysi.state()) {
                case STARTING:
                    setupItemListener(ysi);
                    setupFiringListener(ysi);
                    break;
                case STOPPING:
                case FAILED:
                    var itemListener = itemListenersByInstance.remove(ysi.getName());
                    if (itemListener != null) {
                        removeItemListener(itemListener, ysi);
                    }
                    var firingListener = firingListenersByInstance.remove(ysi.getName());
                    if (firingListener != null) {
                        ysi.getServices(TriggerService.class).forEach(s -> s.removeFiringListener(firingListener));
                    }
                    break;
                default: // NOP
                }
            }
        });
    }

    /**
     * Returns the notifications that are visible to the specified user
     */
    public List<NotificationInfo> getNotifications(User user) {
        return tag2notification.asMap().values().stream()
                .filter(notification -> notification.isVisibleTo(user))
                .sorted()
                .map(Notification::toProto)
                .toList();
    }

    public void addListener(NotificationListener listener) {
        listeners.add(listener);
    }

    public void removeListener(NotificationListener listener) {
        listeners.remove(listener);
    }

    private void setupItemListener(YamcsServerInstance instanceObj) {
        var timelineServices = instanceObj.getServices(TimelineService.class);
        if (timelineServices.isEmpty()) {
            return;
        }

        var timelineService = timelineServices.get(0);

        var itemDb = timelineService.getTimelineItemDb();
        var itemListener = new DefaultItemListener() {
            @Override
            public void onItemUpdated(TimelineItem item) {
                if (item instanceof TimelineActivity activity) {
                    onTimelineActivityUpdated(instanceObj, activity);
                }
            }
        };
        itemDb.addItemListener(itemListener);
        itemListenersByInstance.put(instanceObj.getName(), itemListener);
    }

    private void removeItemListener(ItemListener itemListener, YamcsServerInstance instanceObj) {
        var timelineServices = instanceObj.getServices(TimelineService.class);
        if (timelineServices.isEmpty()) {
            return;
        }

        var timelineService = timelineServices.get(0);
        timelineService.getTimelineItemDb().removeItemListener(itemListener);
    }

    private void onTimelineActivityUpdated(YamcsServerInstance instanceObj, TimelineActivity activity) {
        var tag = activity.getId();
        var instance = instanceObj.getName();
        var status = activity.getStatus();
        var title = getActivityItemTitle(activity);
        var url = getActivityLink(instanceObj, activity);
        var type = activity.getActivityDefinition() == null ? "task" : "activity";

        var statusChanged = !Objects.equals(status, activity.getPrevStatus());
        Notification notification = null;
        if (statusChanged && status == ExecutionStatus.READY) {
            notification = createInfo(instance, tag, title, TIMELINE_AUDIENCE);
            notification.setUrl(url);
            notification.setDescription("This " + type + " is ready for execution");
        } else if (statusChanged && status == ExecutionStatus.FAILED) {
            notification = createError(instance, tag, title, TIMELINE_AUDIENCE);
            notification.setUrl(url);
            notification.setDescription(activity.getFailureReason());
        } else if (statusChanged && status == ExecutionStatus.ABORTED) {
            notification = createInfo(instance, tag, title, TIMELINE_AUDIENCE);
            notification.setUrl(url);
            notification.setDescription("This " + type + " was aborted");
        } else if (statusChanged && status == ExecutionStatus.IN_PROGRESS) {
            notification = createInProgress(instance, tag, title, TIMELINE_AUDIENCE);
            notification.setUrl(url);
            notification.setDescription("Executing " + type + "...");
        } else if (statusChanged && status == ExecutionStatus.SUCCEEDED) {
            notification = createSuccess(instance, tag, title, TIMELINE_AUDIENCE);
            notification.setUrl(url);
        }

        if (notification != null) {
            publish(notification);
        }
    }

    private void setupFiringListener(YamcsServerInstance instanceObj) {
        var triggerServices = instanceObj.getServices(TriggerService.class);
        if (triggerServices.isEmpty()) {
            return;
        }

        var triggerService = triggerServices.get(0);
        Consumer<TriggerFiring> listener = firing -> onTriggerFiring(instanceObj, triggerService, firing);
        triggerService.addFiringListener(listener);
        firingListenersByInstance.put(instanceObj.getName(), listener);
    }

    private void onTriggerFiring(YamcsServerInstance instanceObj, TriggerService triggerService,
            TriggerFiring firing) {
        var tag = firing.getId().toString();
        var instance = instanceObj.getName();
        var title = firing.getTriggerName();
        var decidedBy = firing.getDecidedBy();

        Notification notification;
        switch (firing.getOutcome()) {
        case PENDING_CONFIRMATION:
            notification = Notification.createWarning(instance, tag, title, TRIGGER_AUDIENCE);
            var description = "Waiting for confirmation";
            var trigger = triggerService.getTrigger(firing.getTriggerId().toString());
            if (trigger != null && trigger.getActivity().hasDescription()) {
                description += ": " + trigger.getActivity().getDescription();
            }
            notification.setDescription(description);
            break;
        case STARTED:
            if (decidedBy == null) {
                return; // Only notify about the outcome of a confirmation
            }
            notification = createSuccess(instance, tag, title, TRIGGER_AUDIENCE);
            notification.setDescription("Confirmed by " + decidedBy);
            break;
        case REJECTED:
            notification = createInfo(instance, tag, title, TRIGGER_AUDIENCE);
            notification.setDescription("Rejected by " + decidedBy);
            break;
        case EXPIRED:
            notification = Notification.createWarning(instance, tag, title, TRIGGER_AUDIENCE);
            notification.setDescription(firing.getMessage() != null ? firing.getMessage() : "Expired");
            break;
        case FAILED_TO_START:
            notification = createError(instance, tag, title, TRIGGER_AUDIENCE);
            notification.setDescription("Failed to start activity: " + firing.getMessage());
            break;
        default:
            return;
        }

        notification.setUrl(getTriggerFiringsLink(instanceObj));
        publish(notification);
    }

    private void publish(Notification notification) {
        var priorNotification = tag2notification.getIfPresent(notification.getTag());
        if (priorNotification != null) {
            priorNotification.updateState(notification);
            notification = priorNotification;
        } else {
            tag2notification.put(notification.getTag(), notification);
        }
        var finalNotification = notification;
        listeners.forEach(l -> l.onNotification(finalNotification));
    }

    private String getTriggerFiringsLink(YamcsServerInstance instanceObj) {
        var qsEncoder = new QueryStringEncoder(TRIGGER_FIRINGS_URL);
        qsEncoder.addParam("c", getContext(instanceObj));
        return qsEncoder.toString();
    }

    private static String getContext(YamcsServerInstance instanceObj) {
        var c = instanceObj.getName();
        var firstProcessor = instanceObj.getFirstProcessor();
        if (firstProcessor != null) {
            c += "__" + firstProcessor.getName();
        }
        return c;
    }

    private String getActivityItemTitle(TimelineActivity activity) {
        var title = activity.getName();
        if (title == null) {
            title = "(no title)";
        }
        return title;
    }

    private String getActivityLink(YamcsServerInstance instanceObj, TimelineActivity activity) {
        var qsEncoder = new QueryStringEncoder(TIMELINE_URL);
        qsEncoder.addParam(TIMELINE_URL_C, getContext(instanceObj));

        var start = activity.getStart();
        qsEncoder.addParam(TIMELINE_URL_DATE, TimeEncoding.toString(start));
        return qsEncoder.toString();
    }
}
