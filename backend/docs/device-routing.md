# Device command routing across backend instances

Apply migration `0018_gateway_routing` before starting the upgraded backend.
Each authenticated device WebSocket registers a lease in PostgreSQL. The
device’s readiness messages renew the lease, and a subsequent connection
replaces it. The backend checks socket ownership before accepting readiness
updates, call events, and results. A disconnect only clears its own lease.

A backend instance can enqueue a call command for a device owned by another
instance. The owner polls PostgreSQL every 250 ms while it has device sockets.
Commands expire after 10 seconds and are bound to the lease active when they
were enqueued. Replacing a lease prevents undelivered commands for the old
socket from reaching the replacement socket.

The worker deletes claimed commands in a database transaction before sending
them. If it loses the socket or stops after committing the claim, the delivery
outcome can be uncertain. The worker does not resend the command. The call job
remains PostgreSQL’s source of truth, and the existing Android readiness and
reconciliation paths resolve pending calls and deduplicate by call ID. Device
RPCs that request Android-local transcripts or history still use the socket
owned by the requesting instance.

The scheduler reaps expired command rows and marks devices offline when their
leases expire. The 90-second lease covers three normal Android readiness
intervals. Cross-instance command delivery and lease replacement have
PostgreSQL integration coverage, including a simulation with 100 socket leases
and 25 cross-instance commands. Live carrier load and handset validation are
separate release gates.
