package org.yamcs.http.api;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.yamcs.YamcsServer;
import org.yamcs.api.Observer;
import org.yamcs.http.BadRequestException;
import org.yamcs.http.Context;
import org.yamcs.http.InternalServerErrorException;
import org.yamcs.http.NotFoundException;
import org.yamcs.obsched.HistoryRecord;
import org.yamcs.obsched.InvalidEntryException;
import org.yamcs.obsched.OnboardSchedulerService;
import org.yamcs.obsched.OnboardSchedulerService.SyncMode;
import org.yamcs.obsched.PendingChanges;
import org.yamcs.obsched.ScheduleEntry;
import org.yamcs.obsched.SchedulerCapabilities;
import org.yamcs.obsched.SyncResult;
import org.yamcs.obsched.Upload;
import org.yamcs.protobuf.obsched.AbstractOnboardSchedulerApi;
import org.yamcs.protobuf.obsched.CreateEntryRequest;
import org.yamcs.protobuf.obsched.DeleteEntryRequest;
import org.yamcs.protobuf.obsched.EntryIntent;
import org.yamcs.protobuf.obsched.EntryOptionInfo;
import org.yamcs.protobuf.obsched.EntryState;
import org.yamcs.protobuf.obsched.ForeignItemInfo;
import org.yamcs.protobuf.obsched.GetEntryRequest;
import org.yamcs.protobuf.obsched.GetSchedulerRequest;
import org.yamcs.protobuf.obsched.ListEntriesRequest;
import org.yamcs.protobuf.obsched.ListEntriesResponse;
import org.yamcs.protobuf.obsched.ListSchedulersRequest;
import org.yamcs.protobuf.obsched.ListSchedulersResponse;
import org.yamcs.protobuf.obsched.GetPendingChangesRequest;
import org.yamcs.protobuf.obsched.HistoryRecordInfo;
import org.yamcs.protobuf.obsched.PendingChangesInfo;
import org.yamcs.protobuf.obsched.ReadBackRequest;
import org.yamcs.protobuf.obsched.RecordSource;
import org.yamcs.protobuf.obsched.ReplaceEntryRequest;
import org.yamcs.protobuf.obsched.ScheduleEntryInfo;
import org.yamcs.protobuf.obsched.SchedulerCapabilitiesInfo;
import org.yamcs.protobuf.obsched.SchedulerInfo;
import org.yamcs.protobuf.obsched.SubscribeEntriesRequest;
import org.yamcs.protobuf.obsched.SyncInfo;
import org.yamcs.protobuf.obsched.SyncRequest;
import org.yamcs.protobuf.obsched.SyncStatus;
import org.yamcs.protobuf.obsched.SyncStepInfo;
import org.yamcs.protobuf.obsched.SyncType;
import org.yamcs.protobuf.obsched.UpdateEntryRequest;
import org.yamcs.protobuf.obsched.UploadInfo;
import org.yamcs.security.SystemPrivilege;
import org.yamcs.utils.TimeEncoding;

import com.google.protobuf.Value;

public class OnboardSchedulerApi extends AbstractOnboardSchedulerApi<Context> {

    @Override
    public void listSchedulers(Context ctx, ListSchedulersRequest request, Observer<ListSchedulersResponse> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ReadOnboardSchedule);
        var instance = InstancesApi.verifyInstance(request.getInstance());
        var b = ListSchedulersResponse.newBuilder();
        for (var service : getServices(instance)) {
            b.addSchedulers(toSchedulerInfo(service));
        }
        observer.complete(b.build());
    }

    @Override
    public void getScheduler(Context ctx, GetSchedulerRequest request, Observer<SchedulerInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ReadOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        observer.complete(toSchedulerInfo(service));
    }

    @Override
    public void listEntries(Context ctx, ListEntriesRequest request, Observer<ListEntriesResponse> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ReadOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        long start = request.hasStart() ? TimeEncoding.fromProtobufTimestamp(request.getStart()) : Long.MIN_VALUE;
        long stop = request.hasStop() ? TimeEncoding.fromProtobufTimestamp(request.getStop()) : Long.MAX_VALUE;
        var b = ListEntriesResponse.newBuilder();
        for (var e : service.getEntries(start, stop, request.getIncludeDeleted())) {
            b.addEntries(toEntryInfo(e, request.getDetails()));
        }
        observer.complete(b.build());
    }

    @Override
    public void getEntry(Context ctx, GetEntryRequest request, Observer<ScheduleEntryInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ReadOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        observer.complete(toEntryInfo(verifyEntry(service, request.getId()), true));
    }

    @Override
    public void createEntry(Context ctx, CreateEntryRequest request, Observer<ScheduleEntryInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ControlOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        if (!request.hasCommand()) {
            throw new BadRequestException("command is required");
        }
        if (!request.hasReleaseTime()) {
            throw new BadRequestException("releaseTime is required");
        }
        try {
            var e = service.createEntry(ctx.user, request.getCommand(),
                    request.hasArgs() ? request.getArgs() : null,
                    TimeEncoding.fromProtobufTimestamp(request.getReleaseTime()),
                    request.hasOptions() ? request.getOptions() : null,
                    request.hasDescription() ? request.getDescription() : null,
                    request.getTagsList());
            observer.complete(toEntryInfo(e, true));
        } catch (InvalidEntryException e) {
            throw new BadRequestException(e.getMessage());
        }
    }

    @Override
    public void updateEntry(Context ctx, UpdateEntryRequest request, Observer<ScheduleEntryInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ControlOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        var id = verifyEntry(service, request.getId()).getId();
        try {
            var e = service.updateEntry(ctx.user, id,
                    request.hasCommand() ? request.getCommand() : null,
                    request.hasArgs() ? request.getArgs() : null,
                    request.hasReleaseTime() ? TimeEncoding.fromProtobufTimestamp(request.getReleaseTime()) : null,
                    request.hasOptions() ? request.getOptions() : null,
                    request.hasDescription() ? request.getDescription() : null,
                    request.hasTags() ? request.getTags().getTagsList() : null);
            observer.complete(toEntryInfo(e, true));
        } catch (InvalidEntryException e) {
            throw new BadRequestException(e.getMessage());
        }
    }

    @Override
    public void replaceEntry(Context ctx, ReplaceEntryRequest request, Observer<ScheduleEntryInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ControlOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        var id = verifyEntry(service, request.getId()).getId();
        if (!request.hasCommand()) {
            throw new BadRequestException("command is required");
        }
        if (!request.hasReleaseTime()) {
            throw new BadRequestException("releaseTime is required");
        }
        try {
            var e = service.replaceEntry(ctx.user, id, request.getCommand(),
                    request.hasArgs() ? request.getArgs() : null,
                    TimeEncoding.fromProtobufTimestamp(request.getReleaseTime()),
                    request.hasOptions() ? request.getOptions() : null,
                    request.hasDescription() ? request.getDescription() : null,
                    request.getTagsList());
            observer.complete(toEntryInfo(e, true));
        } catch (InvalidEntryException e) {
            throw new BadRequestException(e.getMessage());
        }
    }

    @Override
    public void deleteEntry(Context ctx, DeleteEntryRequest request, Observer<ScheduleEntryInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ControlOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        var id = verifyEntry(service, request.getId()).getId();
        try {
            observer.complete(toEntryInfo(service.deleteEntry(ctx.user, id), true));
        } catch (InvalidEntryException e) {
            throw new BadRequestException(e.getMessage());
        }
    }

    @Override
    public void getPendingChanges(Context ctx, GetPendingChangesRequest request,
            Observer<PendingChangesInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ReadOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        observer.complete(toPendingChangesInfo(service.getPendingChanges()));
    }

    @Override
    public void readBack(Context ctx, ReadBackRequest request, Observer<SyncInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ControlOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        runSync(ctx, service, SyncMode.READ_BACK, observer);
    }

    @Override
    public void sync(Context ctx, SyncRequest request, Observer<SyncInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ControlOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        runSync(ctx, service, SyncMode.SYNC, observer);
    }

    private void runSync(Context ctx, OnboardSchedulerService service, SyncMode mode, Observer<SyncInfo> observer) {
        service.sync(ctx.user, mode).whenComplete((result, err) -> {
            if (err != null) {
                var cause = err.getCause() != null ? err.getCause() : err;
                if (cause instanceof IllegalStateException) {
                    observer.completeExceptionally(new BadRequestException(cause.getMessage()));
                } else {
                    observer.completeExceptionally(new InternalServerErrorException(cause));
                }
            } else {
                observer.complete(toSyncInfo(result));
            }
        });
    }

    @Override
    public void subscribeEntries(Context ctx, SubscribeEntriesRequest request, Observer<ScheduleEntryInfo> observer) {
        ctx.checkSystemPrivilege(SystemPrivilege.ReadOnboardSchedule);
        var service = verifyService(request.getInstance(), request.getScheduler());
        Consumer<ScheduleEntry> listener = e -> observer.next(toEntryInfo(e, false));
        observer.setCancelHandler(() -> service.removeEntryListener(listener));
        service.addEntryListener(listener);
    }

    private static List<OnboardSchedulerService> getServices(String instance) {
        var ysi = YamcsServer.getServer().getInstance(instance);
        return ysi == null ? new ArrayList<>() : ysi.getServices(OnboardSchedulerService.class);
    }

    static OnboardSchedulerService verifyService(String instance, String scheduler) {
        instance = InstancesApi.verifyInstance(instance);
        for (var service : getServices(instance)) {
            if (service.getSchedulerName().equals(scheduler)) {
                return service;
            }
        }
        throw new NotFoundException("No on-board scheduler named '" + scheduler + "'");
    }

    private static ScheduleEntry verifyEntry(OnboardSchedulerService service, String id) {
        UUID uuid;
        try {
            uuid = UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Invalid entry id '" + id + "'");
        }
        var e = service.getEntry(uuid);
        if (e == null) {
            throw new NotFoundException("No entry " + id);
        }
        return e;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Conversion of the internal model to the API messages

    static SchedulerInfo toSchedulerInfo(OnboardSchedulerService service) {
        var adapter = service.getAdapter();
        var b = SchedulerInfo.newBuilder()
                .setName(service.getSchedulerName())
                .setAdapter(adapter.getType())
                .setProcessor(service.getProcessorName())
                .setCapabilities(toCapabilitiesInfo(adapter.getCapabilities()))
                .setRefLabel(adapter.getRefLabel());
        if (adapter.getRefDescription() != null) {
            b.setRefDescription(adapter.getRefDescription());
        }
        var filterable = adapter.getFilterableOptions();
        for (var opt : adapter.getEntryOptionsSpec().getOptions()) {
            var ob = EntryOptionInfo.newBuilder().setName(opt.getName()).setType(opt.getType().name())
                    .setFilterable(filterable.contains(opt.getName()));
            if (opt.getDescription() != null && !opt.getDescription().isEmpty()) {
                ob.setDescription(String.join(" ", opt.getDescription()));
            }
            var defaultValue = toValue(opt.getDefaultValue());
            if (defaultValue != null) {
                ob.setDefaultValue(defaultValue);
            }
            b.addEntryOptions(ob);
        }
        var lastSync = service.getLastSync();
        if (lastSync != null) {
            b.setLastSync(toSyncInfo(lastSync));
        }
        return b.build();
    }

    private static Value toValue(Object o) {
        if (o instanceof Number n) {
            return Value.newBuilder().setNumberValue(n.doubleValue()).build();
        } else if (o instanceof Boolean bool) {
            return Value.newBuilder().setBoolValue(bool).build();
        } else if (o instanceof String str) {
            return Value.newBuilder().setStringValue(str).build();
        }
        return null;
    }

    private static SchedulerCapabilitiesInfo toCapabilitiesInfo(SchedulerCapabilities c) {
        var b = SchedulerCapabilitiesInfo.newBuilder()
                .setReadBack(c.readBack())
                .setEntryLevelEdit(c.entryLevelEdit())
                .setMinLeadTime(c.minLeadTime());
        for (var s : c.observableStates()) {
            b.addObservableStates(toEntryState(s));
        }
        return b.build();
    }

    /**
     * @param details
     *            include the whole state history; otherwise only the last record
     */
    static ScheduleEntryInfo toEntryInfo(ScheduleEntry e, boolean details) {
        var b = ScheduleEntryInfo.newBuilder()
                .setId(e.getId().toString())
                .setScheduler(e.getScheduler())
                .setCommand(e.getCommand())
                .setArgs(e.getArgs())
                .setReleaseTime(TimeEncoding.toProtobufTimestamp(e.getReleaseTime()))
                .setOptions(e.getOptions())
                .addAllTags(e.getTags())
                .setRevision(e.getRevision())
                .setUploadedRevision(e.getUploadedRevision())
                .setIntent(EntryIntent.valueOf(e.getIntent().name()))
                .setState(toEntryState(e.getState()));
        if (e.getDescription() != null) {
            b.setDescription(e.getDescription());
        }
        if (e.getRef() != null) {
            b.setRef(e.getRef());
        }
        if (e.getStateMessage() != null) {
            b.setStateMessage(e.getStateMessage());
        }
        if (e.getCreated() != 0) {
            b.setCreated(TimeEncoding.toProtobufTimestamp(e.getCreated()));
        }
        if (e.getCreatedBy() != null) {
            b.setCreatedBy(e.getCreatedBy());
        }
        if (e.getModified() != 0) {
            b.setModified(TimeEncoding.toProtobufTimestamp(e.getModified()));
        }
        if (e.getModifiedBy() != null) {
            b.setModifiedBy(e.getModifiedBy());
        }
        for (var u : e.getUploads()) {
            b.addUploads(toUploadInfo(u));
        }
        var history = e.getHistory();
        if (details) {
            for (var h : history) {
                b.addHistory(toHistoryRecordInfo(h));
            }
        } else if (!history.isEmpty()) {
            b.addHistory(toHistoryRecordInfo(history.get(history.size() - 1)));
        }
        return b.build();
    }

    private static UploadInfo toUploadInfo(Upload u) {
        var b = UploadInfo.newBuilder()
                .setCommandId(u.commandId())
                .setTime(TimeEncoding.toProtobufTimestamp(u.time()))
                .setRevision(u.revision());
        if (u.ref() != null) {
            b.setRef(u.ref());
        }
        return b.build();
    }

    private static HistoryRecordInfo toHistoryRecordInfo(HistoryRecord h) {
        var b = HistoryRecordInfo.newBuilder()
                .setTime(TimeEncoding.toProtobufTimestamp(h.time()))
                .setReceptionTime(TimeEncoding.toProtobufTimestamp(h.receptionTime()))
                .setSource(RecordSource.valueOf(h.source().name()));
        if (h.state() != null) {
            b.setState(toEntryState(h.state()));
        }
        if (h.message() != null) {
            b.setMessage(h.message());
        }
        return b.build();
    }

    private static EntryState toEntryState(org.yamcs.obsched.EntryState state) {
        return EntryState.valueOf(state.name());
    }

    private static PendingChangesInfo toPendingChangesInfo(PendingChanges changes) {
        var b = PendingChangesInfo.newBuilder()
                .setTime(TimeEncoding.toProtobufTimestamp(changes.time()))
                .addAllWarnings(changes.warnings());
        for (var step : changes.steps()) {
            b.addSteps(SyncStepInfo.newBuilder()
                    .setDescription(step.getDescription())
                    .addAllEntryIds(step.getEntryIds().stream().map(UUID::toString).toList()));
        }
        return b.build();
    }

    static SyncInfo toSyncInfo(SyncResult r) {
        var b = SyncInfo.newBuilder()
                .setId(r.getId().toString())
                .setType(r.getMode() == SyncMode.READ_BACK ? SyncType.READ_BACK : SyncType.SYNC)
                .setStatus(switch (r.getStatus()) {
                case RUNNING -> SyncStatus.SYNC_RUNNING;
                case SUCCEEDED -> SyncStatus.SYNC_SUCCEEDED;
                case FAILED -> SyncStatus.SYNC_FAILED;
                })
                .setStart(TimeEncoding.toProtobufTimestamp(r.getStart()))
                .setUser(r.getUser())
                .addAllWarnings(r.getWarnings());
        if (r.getStop() != TimeEncoding.INVALID_INSTANT) {
            b.setStop(TimeEncoding.toProtobufTimestamp(r.getStop()));
        }
        if (r.getFailureReason() != null) {
            b.setFailureReason(r.getFailureReason());
        }
        for (var step : r.getSteps()) {
            var sb = SyncStepInfo.newBuilder()
                    .setDescription(step.getDescription())
                    .addAllEntryIds(step.getEntryIds().stream().map(UUID::toString).toList());
            if (step.isDone()) {
                sb.setDone(true);
            }
            if (step.getError() != null) {
                sb.setError(step.getError());
            }
            b.addSteps(sb);
        }
        for (var item : r.getForeignItems()) {
            var fb = ForeignItemInfo.newBuilder()
                    .setRef(item.ref())
                    .setReleaseTime(TimeEncoding.toProtobufTimestamp(item.releaseTime()));
            if (item.description() != null) {
                fb.setDescription(item.description());
            }
            b.addForeignItems(fb);
        }
        return b.build();
    }
}
