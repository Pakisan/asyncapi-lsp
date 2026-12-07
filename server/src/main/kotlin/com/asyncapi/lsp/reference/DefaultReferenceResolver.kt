// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.reference.format.FormatRegistry
import com.asyncapi.lsp.reference.fragment.FragmentExtraction
import com.asyncapi.lsp.reference.fragment.FragmentExtractor
import com.asyncapi.lsp.reference.policy.ResolutionLimits

/**
 * The resolution chain.
 *
 * Every reference goes through the same six steps, in this order, and each one can end the whole
 * thing. Reading them in order is the fastest way to understand what resolving a reference means
 * in this plugin:
 *
 * 1. **Read the reference.** `$ref: ../shared/messages.yaml#/myMessage` becomes a [ReferenceUri]:
 *    a location, a fragment, and which of the three kinds it is. A reference that cannot be read
 *    at all ends here as [ReferenceError.MalformedReference] - the document is wrong, and no
 *    amount of retrying or allowing hosts will change that.
 *
 * 2. **Work out which document it names.** The location is resolved against the document the
 *    reference was written in, producing a [ReferenceIdentity]: an absolute URI plus the pointer.
 *    This is where a relative path becomes a real place, and it is why the same relative path
 *    means a file in one document and a URL in another - see [ReferenceLocations].
 *
 * 3. **Refuse to go in circles.** If that identity is already on the path that led here, following
 *    it would loop. The whole chain is reported, so the message shows the loop rather than only
 *    announcing one.
 *
 * 4. **Refuse to go too deep.** A chain that is not a loop but is longer than the configured limit
 *    is stopped too. This is a guard on effort, not a statement about the document.
 *
 * 5. **Get the document.** A local reference reads the document it was written in - already
 *    parsed, at most once, by [ResolutionOrigin]. Anything else is handed to the [DocumentLoader],
 *    which reaches it, decides its format and parses it. Three outcomes matter here: it loaded, it
 *    failed, or it is waiting for the user to say whether the host may be reached at all.
 *
 * 6. **Walk the fragment.** A reference without a fragment is already finished - it named the whole
 *    document. One with a fragment is handed to the [FragmentExtractor] for the document's format,
 *    which finds the element, explains precisely why it could not, or reports that the path ran
 *    into a reference before it ran out of steps.
 *
 * 7. **Follow whatever reference was met, and carry on.** A fragment is a path, and every value
 *    along it - each step, and the value it ends on - may be a reference to another object instead
 *    of the object itself. `#/myServers/kafka` may find `myServers` standing for another file, or
 *    find `kafka` itself doing so; both mean the search continues in the document that reference
 *    names, with whatever path was left over. Handing a reference back as the answer would tell the
 *    reader how the document is stored rather than what they asked about. Steps 3 and 4 guard this:
 *    a chain that loops or runs long is caught exactly as one written across separate documents is.
 *
 *    What is *not* followed is a reference sitting inside the content - a message's payload, a
 *    server's bindings. Those are separate references that the reader resolves by opening them;
 *    following them here would pull whole trees of documents into a single click.
 *
 * ### Where to extend this
 *
 * - **A new kind of location** (a new scheme, a catalog, a bundled resource): add a
 *   [com.asyncapi.lsp.reference.source.ContentSource]. Step 5 finds it by scheme; no step
 *   here changes.
 * - **A new format**: add a [com.asyncapi.lsp.reference.format.DocumentCodec] to the
 *   [FormatRegistry]. Steps 5 and 6 pick it up from what it declares.
 * - **A different way of addressing fragments** (XPath into XML): add a [FragmentExtractor] and
 *   teach [FragmentExtractor.forFormat] to choose it. Step 6 is the only place affected.
 * - **Retrying a failed reference**: there is nothing to undo, because resolution writes no state -
 *   calling `resolve` again with the same arguments is the retry. That is why a failure is a value
 *   here and not a recorded condition.
 *
 * @param documentLoader reaches and parses documents. In the plugin this is a
 *        [CoalescingDocumentLoader] wrapping a [SourceDocumentLoader], so that concurrent
 *        references to one document share a single load
 * @param formats used to find the codec that writes an extracted fragment back to text
 * @param limits how deep a chain may go
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
class DefaultReferenceResolver(
    private val documentLoader: DocumentLoader,
    private val formats: FormatRegistry = FormatRegistry.DEFAULT,
    private val limits: ResolutionLimits = ResolutionLimits(),
) : ReferenceResolver {

    override suspend fun resolve(rawReference: String, origin: ResolutionOrigin): ReferenceResolution {
        // Step 1: read the reference.
        val reference = try {
            ReferenceUri.parse(rawReference)
        } catch (syntaxProblem: ReferenceUriSyntaxException) {
            return failedToParse(rawReference, syntaxProblem)
        }

        return resolve(reference, origin)
    }

    /**
     * Steps 2 to 7, for a reference that has already been read.
     *
     * Separate from [resolve] because the chain re-enters here with references it built rather than
     * read - a reference met along a path, continued with the steps that were left. Those are
     * already values, and turning them back into text to be parsed again would decode a fragment
     * twice.
     */
    private suspend fun resolve(reference: ReferenceUri, origin: ResolutionOrigin): ReferenceResolution {
        val rawReference = reference.raw

        // Step 2: work out which document it names.
        val identity = try {
            ReferenceIdentity.of(origin.baseUri, reference)
        } catch (syntaxProblem: ReferenceUriSyntaxException) {
            return ReferenceResolution.Failed(
                reference,
                ReferenceError.MalformedReference(rawReference, syntaxProblem.reason, syntaxProblem),
            )
        }

        // Step 3: refuse to go in circles.
        if (origin.leadsBackTo(identity)) {
            return ReferenceResolution.Failed(
                reference,
                ReferenceError.CircularReference(origin.chain + identity),
            )
        }

        // Step 4: refuse to go too deep.
        if (origin.depth >= limits.maxDepth) {
            return ReferenceResolution.Failed(reference, ReferenceError.DepthExceeded(limits.maxDepth))
        }

        // Step 5: get the document the reference names.
        val document = when (val outcome = documentFor(reference, identity, origin)) {
            is DocumentLoadOutcome.Failed -> return ReferenceResolution.Failed(reference, outcome.error)
            is DocumentLoadOutcome.AccessDecisionRequired ->
                return ReferenceResolution.AwaitingAccessDecision(reference, outcome.host, outcome.url)
            is DocumentLoadOutcome.Loaded -> outcome.document
        }

        // Step 6: narrow to the fragment, when there is one. The whole document is reported
        // alongside it either way, because references written inside the content are resolved
        // against the document's root rather than against the fragment.
        val content = if (reference.addressesFragment) {
            when (val extraction = extractFragment(reference, document)) {
                is FragmentExtraction.Extracted -> extraction.content
                is FragmentExtraction.Failed -> return ReferenceResolution.Failed(reference, extraction.error)
                // The path met a reference before it ran out of steps: the rest of it belongs to
                // the document that reference names.
                is FragmentExtraction.CrossesReference -> return continueFrom(
                    metReference = extraction.reference,
                    remainingPath = extraction.remainingPath,
                    origin = origin.descendInto(identity, document),
                ).reportedAs(reference)
            }
        } else {
            document
        }

        // Step 7: the value the path arrived at may be a reference too, and so may a whole document
        // that was named without a fragment.
        val metReference = JsonReferences.writtenIn(content.tree)
            ?: return ReferenceResolution.Resolved(
                reference,
                content = content,
                document = document,
                target = identity,
                hops = origin.chain + identity,
            )

        return continueFrom(
            metReference = metReference,
            remainingPath = DocumentPath.ROOT,
            origin = origin.descendInto(identity, document),
        ).reportedAs(reference)
    }

    /**
     * Carries on from a reference the chain ran into, with whatever path was left over.
     *
     * The two are put back together into a single reference - `./servers.json` plus `/kafka` is
     * `./servers.json#/kafka` - and resolved from the document that reference was written in. That
     * is what makes a relative path mean a file next to *that* document, and what lets the ordinary
     * guards apply: the step just taken is on the chain, so a loop is caught, and the depth limit
     * counts it like any other.
     */
    private suspend fun continueFrom(
        metReference: String,
        remainingPath: DocumentPath,
        origin: ResolutionOrigin,
    ): ReferenceResolution {
        val continued = try {
            ReferenceUri.parse(metReference).followedBy(remainingPath)
        } catch (syntaxProblem: ReferenceUriSyntaxException) {
            return failedToParse(metReference, syntaxProblem)
        }

        return resolve(continued, origin)
    }

    private fun extractFragment(reference: ReferenceUri, document: ResolvedContent): FragmentExtraction =
        FragmentExtractor.forFormat(document.format)
            .extract(document, reference, formats.codecFor(document.format))

    /**
     * Re-labels an outcome with the reference the caller asked about.
     *
     * Only the label changes: what was resolved, or what failed, is left exactly as it came back
     * from the step that produced it.
     */
    private fun ReferenceResolution.reportedAs(reference: ReferenceUri): ReferenceResolution = when (this) {
        is ReferenceResolution.Resolved -> copy(reference = reference)
        is ReferenceResolution.Failed -> copy(reference = reference)
        is ReferenceResolution.AwaitingAccessDecision -> copy(reference = reference)
        // Neither is ever returned by `resolve`; they are states a caller holds, not outcomes.
        is ReferenceResolution.Pending, is ReferenceResolution.Resolving -> this
    }

    /**
     * The whole document the reference names.
     *
     * A local reference is the one case that loads nothing: the document is the one the reference
     * was written in, which the caller already has. Reading it through [ResolutionOrigin] means it
     * is parsed at most once no matter how many local references a document contains.
     */
    private suspend fun documentFor(
        reference: ReferenceUri,
        identity: ReferenceIdentity,
        origin: ResolutionOrigin,
    ): DocumentLoadOutcome {
        if (!reference.kind.requiresLoading) {
            return try {
                DocumentLoadOutcome.Loaded(origin.baseDocument.value)
            } catch (parseFailure: Exception) {
                // The document holding the reference could not be parsed. Reported against that
                // document, because that is where the problem is - not in the reference.
                DocumentLoadOutcome.Failed(
                    ReferenceError.ParseFailure(
                        uri = origin.baseUri,
                        format = DocumentFormat.UNKNOWN,
                        detail = parseFailure.message ?: "the document holding this reference is unreadable",
                        cause = parseFailure,
                    ),
                )
            }
        }

        return documentLoader.load(identity.documentUri, reference)
    }

    /**
     * A reference that could not be read has no [ReferenceUri] to report itself with, so a
     * placeholder standing for "this text, whatever it is" is built for the failure to carry.
     */
    private fun failedToParse(
        rawReference: String,
        syntaxProblem: ReferenceUriSyntaxException,
    ): ReferenceResolution.Failed = ReferenceResolution.Failed(
        reference = ReferenceUri(
            raw = rawReference,
            kind = ReferenceKind.LOCAL,
            location = null,
            fragment = null,
        ),
        error = ReferenceError.MalformedReference(rawReference, syntaxProblem.reason, syntaxProblem),
    )
}
