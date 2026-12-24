-- Migration V100: Clear all old support tickets and messages as requested for clean queue slate
DELETE FROM support_ticket_messages;
DELETE FROM support_tickets;
