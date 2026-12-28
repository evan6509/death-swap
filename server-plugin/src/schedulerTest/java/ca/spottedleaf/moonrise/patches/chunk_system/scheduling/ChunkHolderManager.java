package ca.spottedleaf.moonrise.patches.chunk_system.scheduling;

public interface ChunkHolderManager {
    int MAX_TICKET_LEVEL = 0;
    void addTicketAtLevel(Object... args);
    void removeTicketAtLevel(Object... args);
}
