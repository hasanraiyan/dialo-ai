"use client";

import { useEffect, useId, useRef, useState } from "react";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Input } from "@/components/ui/input";
import { Button } from "@/components/ui/button";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";
import { FormField } from "@/components/patterns/form-field";
import { ApiError, apiMessage, queryString } from "@/lib/live-api";
import type { TraceDetail, TraceSummary } from "@/lib/trace-tree";
import { Data, Heading, RecordTable, Records, date } from "./data";
import { Operation } from "./operation";
import { useSession } from "./session";
import { Waterfall } from "./waterfall";

const columns = ["Trace ID", "Updated", "Status", "Spans", "Detail"];
const summaryRow = (item: TraceSummary) => [item.trace_id, date(item.updated_at), item.status, item.span_count];
const statuses = ["ok", "running", "error", "cancelled", "unknown"];
const fields = [["model", "Model"], ["provider", "Provider"], ["from_time", "From"], ["to_time", "Through"]] as const;

export function TraceDirectory({ admin = false }: { admin?: boolean }) {
  const { api } = useSession();
  const fieldId = useId();
  const [filters, setFilters] = useState("");
  const [invalid, setInvalid] = useState("");
  const [owner, setOwner] = useState("");
  const [selection, setSelection] = useState("");
  const [result, setResult] = useState<TraceSummary[]>();
  const [offset, setOffset] = useState(0);
  const [revision, setRevision] = useState(0);
  const searchRevision = useRef(0);
  const limit = 25;
  const adminBase = "/admin/users/" + encodeURIComponent(owner) + "/traces";
  return <section className="space-y-4">
    <Heading title={admin ? "Trace diagnostics" : "Traces"} description={admin ? "Search an account’s operational traces. Diagnostic reads are audited." : "Inspect the timing and outcome of your Cloud and Android spans."} />
    <form className="grid items-end gap-3 rounded-lg border border-border bg-card p-4 sm:grid-cols-2 xl:grid-cols-3" onSubmit={(event) => {
      event.preventDefault();
      const form = new FormData(event.currentTarget);
      const values = Object.fromEntries([...form].map(([key, value]) => [key, String(value).trim()]));
      const from = values.from_time ? new Date(values.from_time).toISOString() : undefined;
      const to = values.to_time ? new Date(values.to_time).toISOString() : undefined;
      if (from && to && from >= to) { setInvalid("The end time must follow the start time."); return; }
      searchRevision.current++;
      setInvalid("");
      setOwner(values.owner ?? "");
      setFilters(queryString({ model: values.model, provider: values.provider, status: values.status, from_time: from, to_time: to }));
      setSelection("");
      setResult(undefined);
      setOffset(0);
    }}>
      {admin && <FormField id={`${fieldId}-owner`} label="Account ID">{(props) =>
        <Input {...props} name="owner" required />
      }</FormField>}
      {fields.map(([name, label]) => <FormField key={name} id={`${fieldId}-${name}`} label={label}>{(props) =>
        <Input {...props} name={name} type={name.endsWith("_time") ? "datetime-local" : "text"} maxLength={name === "provider" ? 40 : 100} />
      }</FormField>)}
      <FormField id={`${fieldId}-status`} label="Status">{(props) =>
        <NativeSelect {...props} name="status" className="w-full">
          <NativeSelectOption value="">All statuses</NativeSelectOption>
          {statuses.map((status) => <NativeSelectOption key={status}>{status}</NativeSelectOption>)}
        </NativeSelect>
      }</FormField>
      <Button type="submit" className="sm:justify-self-start">{admin ? "Set search filters" : "Apply filters"}</Button>
    </form>
    {invalid && <Alert variant="destructive"><AlertDescription>{invalid}</AlertDescription></Alert>}
    {admin ? owner && <>
      <Operation key={adminBase + filters} reason label="Search account traces" description="Record the reason and search traces scoped to this account."
        run={async (reason) => {
          const search = ++searchRevision.current;
          const query = queryString({ limit, offset });
          const rows = await api.request<TraceSummary[]>(adminBase + "/search" + (filters ? filters + "&" + query.slice(1) : query),
            { method: "POST", body: { reason } });
          if (search === searchRevision.current) setResult(rows);
        }} />
      {result && <>
        <RecordTable items={result} columns={columns} rowKey={(item) => item.trace_id}
          row={(item) => [...summaryRow(item), <Button key="inspect" variant="outline" onClick={() => setSelection(item.trace_id)}>Inspect</Button>]} />
        <div role="group" aria-label="Trace result pages" className="flex flex-wrap gap-2">
          <Button variant="outline" disabled={!offset} onClick={() => { searchRevision.current++; setOffset(offset - limit); setResult(undefined); setSelection(""); }}>Previous</Button>
          <Button variant="outline" disabled={result.length < limit} onClick={() => { searchRevision.current++; setOffset(offset + limit); setResult(undefined); setSelection(""); }}>Next</Button>
        </div>
      </>}
      {selection && <AdminTraceDetail key={adminBase + selection} path={adminBase + "/" + encodeURIComponent(selection)} />}
    </> : <>
      <Records<TraceSummary> path={"/traces" + filters} revision={revision} columns={columns} rowKey={(item) => item.trace_id}
        row={(item) => [...summaryRow(item), <Button key="inspect" variant="outline" onClick={() => setSelection(item.trace_id)}>Inspect</Button>]} />
      {selection && <Data<TraceDetail> path={"/traces/" + encodeURIComponent(selection)} revision={revision}>{(trace) =>
        <Waterfall trace={trace} controls={<div className="flex flex-wrap gap-2">
          <Operation label="Delete trace" destructive description="Permanently delete this trace and its stored diagnostic content."
            run={async () => {
              await api.request("/traces/" + encodeURIComponent(selection), { method: "DELETE" });
              setSelection("");
              setRevision(revision + 1);
            }} />
          <Operation label="Delete diagnostic content" destructive description="Remove stored diagnostic text from this trace."
            run={async () => {
              await api.request("/traces/" + encodeURIComponent(selection) + "/content", { method: "DELETE" });
              setRevision(revision + 1);
            }} />
        </div>} />
      }</Data>}
    </>}
  </section>;
}

function AdminTraceDetail({ path }: { path: string }) {
  const { api } = useSession();
  const [trace, setTrace] = useState<TraceDetail>();
  const [content, setContent] = useState<Map<string, string>>();
  const [unavailable, setUnavailable] = useState(false);
  const requests = useRef(new AbortController());
  useEffect(() => {
    const controller = new AbortController();
    requests.current = controller;
    return () => controller.abort();
  }, []);
  return <div className="space-y-3">
    {!trace && <Operation reason label="Open trace metadata" description="Record the reason and inspect this account’s trace metadata."
      run={async (reason) => setTrace(await api.request<TraceDetail>(path + "/metadata-access",
        { method: "POST", body: { reason }, signal: requests.current.signal }))} />}
    {trace && <Waterfall trace={trace} content={content} controls={<div className="space-y-2">
      {content ? <Button variant="outline" onClick={() => setContent(undefined)}>Hide diagnostic content</Button>
        : <Operation reason label="Request redacted diagnostic content"
          description="Dialo will check your permissions and the owner’s current consent before returning redacted text."
          run={async (reason) => {
            setUnavailable(false);
            try {
              const rows = await api.request<{ span_id: string; redacted_content: string }[]>(path + "/content-access",
                { method: "POST", body: { reason }, signal: requests.current.signal });
              if (rows.length) setContent(new Map(rows.map((row) => [row.span_id, row.redacted_content])));
              else setUnavailable(true);
            } catch (error) {
              if (error instanceof ApiError && error.status === 404) setUnavailable(true);
              else throw new TypeError(apiMessage(error));
            }
          }} />}
      {unavailable && <Alert role="status"><AlertDescription>Diagnostic content is unavailable. Access requires authorization and owner consent.</AlertDescription></Alert>}
    </div>} />}
  </div>;
}
