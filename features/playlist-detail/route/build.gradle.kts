plugins {
    alias(chipbox.plugins.feature.api)
}

// Route key only. `:api`'s State reaches Compose + Coil, which can't load under Node; splitting the
// key out lets `:cbox:common:webroutes` depend on it and keep its jsNodeTest. Add no UI deps here.
