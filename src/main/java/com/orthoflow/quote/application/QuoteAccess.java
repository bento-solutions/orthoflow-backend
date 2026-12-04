package com.orthoflow.quote.application;

import com.orthoflow.common.security.AuthenticatedUser;
import com.orthoflow.quote.domain.model.Quote;

/**
 * Who reads a private devis: the user who wrote it and the admins. Every other doctor and
 * assistant of the clinic sees it nowhere, as if it did not exist.
 */
final class QuoteAccess {

    private QuoteAccess() {
    }

    static boolean seesAll(AuthenticatedUser user) {
        return "ADMIN".equals(user.role());
    }

    static boolean mayRead(Quote quote, AuthenticatedUser user) {
        return !quote.isPrivateToAuthor() || maySetPrivate(quote, user);
    }

    /** The author or an admin: the only ones who hide a devis, and who show it again. */
    static boolean maySetPrivate(Quote quote, AuthenticatedUser user) {
        return seesAll(user) || user.id().equals(quote.getCreatedBy());
    }
}
