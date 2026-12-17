# Google Play data safety

Android has no privacy manifest file: you declare data collection in the Play Console data
safety form. This is what the SDK collects, so you can fill that form for the parts it adds.
Your own `track` attributes are yours to declare.

Nothing below is collected or sent before `setConsent(Consent.GRANTED)`; `DENIED` and a revoke
delete the queue, the anonymous id and the personalization flag from `dir`.

| Play data type                   | Collected                       | Shared | Purpose (Play wording)       | Notes                                                                         |
| -------------------------------- | ------------------------------- | ------ | ---------------------------- | ----------------------------------------------------------------------------- |
| Device or other IDs              | Yes                             | No     | Analytics                    | Random UUIDv7 anonymous id in `dir/bvr_aid`; no advertising id, no Android id |
| User IDs                         | Only if you call `identify`     | No     | Analytics, App functionality | The account id you pass                                                       |
| App interactions                 | Yes                             | No     | Analytics                    | Event names, screen views, lifecycle events                                   |
| Other actions (deep links)       | Only if you call `openUrl`      | No     | Analytics                    | `utm_*` parameters and the link path; the rest of the query is dropped        |
| Device or other IDs (push token) | Only if you call `setPushToken` | No     | App functionality            | Used to message this install                                                  |
| Approximate location             | No                              |        |                              | The edge may derive country from the IP; the SDK sends no location            |

Answers for the form's security section:

- Data is encrypted in transit: yes (HTTPS to the edge endpoint).
- Users can request deletion: yes. Revoking consent purges on-device data and sends a
  `consent.revoke` notice; erasure of server-side data goes through your property's data
  subject request flow.
- "Shared" is No: events go to your own Bivrotha property, which acts as your processor.
  If you forward events to other tools through destinations, declare those as sharing.
