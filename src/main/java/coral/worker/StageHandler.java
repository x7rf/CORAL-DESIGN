package coral.worker;

import coral.worker.WorkQueue.WorkItem;

/**
 * Does one kind of background job. Detection, repair, validation and deployment each add their
 * handlers in later stages; the worker only runs kinds that have a handler.
 */
public interface StageHandler {

    WorkKind kind();

    void handle(WorkItem item) throws Exception;
}
