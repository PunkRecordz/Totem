#[derive(Copy, Clone)]
pub(super) enum ContainerFrame {
    Compound,
    List { elem_type: u8, remaining: usize },
}

const INLINE_STACK_CAPACITY: usize = 16;

pub(super) struct ContainerStack {
    inline: [ContainerFrame; INLINE_STACK_CAPACITY],
    len: usize,
    spill: Vec<ContainerFrame>,
}

impl ContainerStack {
    #[inline(always)]
    pub(super) fn new() -> Self {
        Self {
            inline: [ContainerFrame::Compound; INLINE_STACK_CAPACITY],
            len: 0,
            spill: Vec::new(),
        }
    }

    #[inline(always)]
    pub(super) fn is_empty(&self) -> bool {
        self.len == 0
    }

    #[inline(always)]
    pub(super) fn push(&mut self, frame: ContainerFrame) {
        if self.len < INLINE_STACK_CAPACITY {
            self.inline[self.len] = frame;
        } else {
            self.spill.push(frame);
        }
        self.len += 1;
    }

    #[inline(always)]
    pub(super) fn pop(&mut self) {
        self.len -= 1;
        if self.len >= INLINE_STACK_CAPACITY {
            self.spill.pop();
        }
    }

    #[inline(always)]
    pub(super) fn top(&self) -> ContainerFrame {
        let index = self.len - 1;
        if index < INLINE_STACK_CAPACITY {
            self.inline[index]
        } else {
            self.spill[index - INLINE_STACK_CAPACITY]
        }
    }

    #[inline(always)]
    pub(super) fn top_mut(&mut self) -> &mut ContainerFrame {
        let index = self.len - 1;
        if index < INLINE_STACK_CAPACITY {
            &mut self.inline[index]
        } else {
            &mut self.spill[index - INLINE_STACK_CAPACITY]
        }
    }
}
